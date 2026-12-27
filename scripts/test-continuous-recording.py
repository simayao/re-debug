#!/usr/bin/env python3
"""Exercise continuous recording with concurrent HTTP requests against a real Spring Boot JVM."""
import argparse
import base64
import concurrent.futures
import json
import os
from pathlib import Path
import re
import socket
import subprocess
import tempfile
import threading
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))
TOKEN = "continuous-integration-test"


def request(url, method="GET", headers=None, body=None):
    req = urllib.request.Request(url, data=body, method=method, headers=headers or {})
    try:
        response = OPENER.open(req, timeout=40)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        return response.status, response.read().decode()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--default-policy", action="store_true", help="verify saturation skips only recording")
    args = parser.parse_args()
    version = next(line.split("=", 1)[1].strip() for line in (ROOT / "gradle.properties").read_text().splitlines()
                   if line.startswith("pluginVersion="))
    app_version = ET.parse(ROOT / "sample-app/pom.xml").getroot().find("{http://maven.apache.org/POM/4.0.0}version").text
    agent = ROOT / f"agent/build/libs/redebug-agent-{version}-all.jar"
    app = ROOT / f"sample-app/target/redebug-sample-app-{app_version}.jar"
    assert agent.is_file() and app.is_file(), "Build Agent and sample-app first"
    output = Path(tempfile.mkdtemp(prefix="redebug-continuous-"))
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    base = f"http://127.0.0.1:{port}"
    encode = lambda value: base64.urlsafe_b64encode(value.encode()).decode().rstrip("=")
    options = (f"output64={encode(str(output))};include64={encode('com.github.redebug.sample')};"
               f"port=0;token={TOKEN};maxConcurrentRecordings=4")
    if not args.default_policy:
        options += ";admissionPolicy=wait"
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if "JAVA_HOME" in os.environ else "java"
    log = (output / "application.log").open("w")
    process = subprocess.Popen([java, f"-javaagent:{agent}={options}", "-jar", str(app), f"--server.port={port}", "--server.address=127.0.0.1"],
                               stdout=log, stderr=subprocess.STDOUT)
    stop_poll = threading.Event()
    poller = None
    peak = [0]

    def await_value(operation):
        deadline = time.monotonic() + 40
        while time.monotonic() < deadline:
            assert process.poll() is None, f"Spring Boot exited; see {output}"
            try:
                result = operation()
                if result:
                    return result
            except (OSError, ValueError):
                pass
            time.sleep(.02)
        raise AssertionError(f"Timed out; evidence: {output}")

    try:
        await_value(lambda: request(base + "/ping")[0] == 200)
        endpoint = next((output / ".agents").glob("*.properties"))
        properties = dict(line.split("=", 1) for line in endpoint.read_text().splitlines() if line and not line.startswith("#"))
        control = "http://127.0.0.1:" + properties["port"]
        headers = {"X-ReDebug-Token": TOKEN, "X-ReDebug-Instance": properties["instance"]}
        status = lambda: json.loads(request(control + "/status", headers=headers)[1])
        assert "continuousRecording" in status()["capabilities"]
        filters = {**headers, "X-ReDebug-Method": "POST", "X-ReDebug-Path": "/filelist"}
        assert request(control + "/start", "POST", filters)[0] == 200
        assert status()["state"] == "continuous"
        assert request(base + "/ping")[0] == 200  # An unmatched request must not be recorded.

        def poll():
            while not stop_poll.is_set():
                peak[0] = max(peak[0], status()["inFlight"])
                stop_poll.wait(.005)
        poller = threading.Thread(target=poll, daemon=True)
        poller.start()

        def send(index):
            code, body = request(base + "/filelist", "POST", {"Content-Type": "application/json"},
                                 json.dumps({"path": f"/continuous-{index}"}).encode())
            assert code == 200, body
            assert json.loads(body)["path"] == f"/continuous-{index}"
        # Two independent waves prove that completion does not consume continuous admission.
        with concurrent.futures.ThreadPoolExecutor(max_workers=24) as pool:
            list(pool.map(send, range(16)))
            list(pool.map(send, range(16, 40)))
        await_value(lambda: status()["inFlight"] == 0)
        stats = status()
        completed, skipped = stats["completedRecordings"], stats["skippedAdmissions"]
        assert completed + skipped == 40 and completed > 0, stats
        assert stats["timedOutAdmissions"] == 0 and stats["waitingAdmissions"] == 0
        if args.default_policy:
            assert stats["admissionPolicy"].lower() == "skip" and skipped > 0, stats
        else:
            assert completed == 40 and peak[0] > 1
        assert peak[0] <= 4
        assert request(control + "/stop", "POST", headers)[0] == 200
        assert status()["state"] == "idle"
        send(999)
        assert len(list(output.glob("*/recording.json"))) == completed
        seen = set()
        for manifest_path in output.glob("*/recording.json"):
            directory = manifest_path.parent
            manifest = json.loads(manifest_path.read_text())
            assert not manifest["truncated"], manifest
            index = int(json.loads((directory / "request-body.bin").read_text())["path"].split("-")[-1])
            assert index not in seen
            seen.add(index)
            calls = [json.loads(line) for line in (directory / "calls.jsonl").read_text().splitlines()]
            starts = [call for call in calls if call["kind"] == "CALL_START"]
            assert any(call["methodName"] == "fileList" for call in starts)
            assert any(call["methodName"] == "listFiles" for call in starts)
            assert len(starts) * 2 == len(calls)
            snapshots = (directory / "snapshots.jsonl").read_text()
            assert set(map(int, re.findall(r"/continuous-(\d+)", snapshots))) == {index}
        assert len(seen) == completed and seen <= set(range(40))
        assert status()["failedRecordings"] == 0
        assert status()["interruptedAdmissions"] == 0
        print(f"PASS: 40 HTTP successes, {completed} recorded, {skipped} skipped in two waves, peak in-flight={peak[0]}, isolated snapshots, stop verified.")
        print("Evidence:", output)
    finally:
        stop_poll.set()
        if poller:
            poller.join(5)
        process.terminate()
        try:
            process.wait(10)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()
        log.close()


if __name__ == "__main__":
    main()
