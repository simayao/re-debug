#!/usr/bin/env python3
"""Verify process discovery and correlated recording against two real Spring Boot JVMs."""
import base64
import json
import os
from pathlib import Path
import socket
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))
TOKEN = "redebug-multi-process-test"


def request(url, method="GET", headers=None, body=None):
    req = urllib.request.Request(url, data=body, method=method, headers=headers or {})
    try:
        response = OPENER.open(req, timeout=10)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        return response.status, response.read().decode()


def await_value(operation, processes, timeout=40):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        assert all(process.poll() is None for process in processes), "A target JVM exited unexpectedly"
        try:
            value = operation()
            if value:
                return value
        except (OSError, ValueError):
            pass
        time.sleep(0.05)
    raise AssertionError("Timed out waiting for target state")


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def main():
    version = next(line.split("=", 1)[1].strip() for line in (ROOT / "gradle.properties").read_text().splitlines()
                   if line.startswith("pluginVersion="))
    sample_version = ET.parse(ROOT / "sample-app/pom.xml").getroot().find("{http://maven.apache.org/POM/4.0.0}version").text
    agent = ROOT / f"agent/build/libs/redebug-agent-{version}-all.jar"
    app = ROOT / f"sample-app/target/redebug-sample-app-{sample_version}.jar"
    assert agent.is_file() and app.is_file(), "Build Agent and sample application first"
    output = Path(tempfile.mkdtemp(prefix="redebug-multi-process-"))
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if "JAVA_HOME" in os.environ else "java"
    encode = lambda value: base64.urlsafe_b64encode(value.encode()).decode().rstrip("=")
    processes, logs, endpoints, bases = [], [], [], []
    try:
        for index in range(2):
            port = free_port()
            while any(base.endswith(f":{port}") for base in bases):
                port = free_port()
            bases.append(f"http://127.0.0.1:{port}")
            options = (f"output64={encode(str(output))};include64={encode('com.github.redebug.sample')};"
                       f"port=0;token={TOKEN};runName64={encode('Service ' + str(index))}")
            log = (output / f"service-{index}.log").open("w")
            logs.append(log)
            process = subprocess.Popen([java, f"-javaagent:{agent}={options}", "-jar", str(app), f"--server.port={port}"],
                                       cwd=ROOT / "sample-app", stdout=log, stderr=subprocess.STDOUT)
            processes.append(process)
        await_value(lambda: len(list(output.glob(".agents/*.properties"))) == 2, processes)
        for file in output.glob(".agents/*.properties"):
            fields = dict(line.split("=", 1) for line in file.read_text().splitlines() if line and not line.startswith("#"))
            assert "token" not in fields
            control = "http://127.0.0.1:" + fields["port"]
            headers = {"X-ReDebug-Token": TOKEN, "X-ReDebug-Instance": fields["instance"]}
            status = json.loads(request(control + "/status", headers=headers)[1])
            assert status["agentVersion"] == version and status["instanceId"] == fields["instance"]
            assert status["processId"] == fields["pid"]
            index = next(i for i, process in enumerate(processes) if process.pid == int(fields["pid"]))
            endpoints.append((control, headers, index))
        assert endpoints[0][0] != endpoints[1][0]
        for base in bases:
            await_value(lambda: request(base + "/ping")[0] == 200, processes)
        control, headers, index = endpoints[0]
        filters = {**headers, "X-ReDebug-Method": "POST", "X-ReDebug-Path": "/filelist",
                   "X-ReDebug-Match-Header": "X-ReDebug-Request-ID", "X-ReDebug-Match-Value": "selected-request"}
        assert request(control + "/arm", "POST", filters)[0] == 200
        stale = {**endpoints[1][1], "X-ReDebug-Instance": headers["X-ReDebug-Instance"]}
        assert request(endpoints[1][0] + "/arm", "POST", stale)[0] == 409
        assert json.loads(request(endpoints[1][0] + "/status", headers=endpoints[1][1])[1])["state"] == "idle"
        assert request(bases[index] + "/ping")[0] == 200
        body = b'{"path":"/tmp/multi-process"}'
        assert request(bases[index] + "/filelist", "POST", {"Content-Type": "application/json"}, body)[0] == 200
        assert json.loads(request(control + "/status", headers=headers)[1])["state"] == "armed"
        assert request(bases[index] + "/filelist", "POST", {"Content-Type": "application/json",
                       "X-ReDebug-Request-ID": "selected-request"}, body)[0] == 200
        await_value(lambda: json.loads(request(control + "/status", headers=headers)[1])["state"] == "idle", processes)
        recordings = list(output.glob("*/recording.json"))
        assert len(recordings) == 1
        manifest = json.loads(recordings[0].read_text())
        assert manifest["request"]["method"] == "POST" and manifest["request"]["url"].endswith("/filelist")
        assert manifest["agentVersion"] == version
        assert recordings[0].with_name("snapshots.jsonl").stat().st_size > 0
        print("PASS: two JVMs discovered, independent ports and identities, stale instance refused before arm")
        print("PASS: unrelated GET and uncorrelated POST retained the arm; exactly one matching request recorded")
        print("Evidence:", output)
    finally:
        for process in processes:
            process.terminate()
        for process in processes:
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=5)
        for log in logs:
            log.close()


if __name__ == "__main__":
    main()
