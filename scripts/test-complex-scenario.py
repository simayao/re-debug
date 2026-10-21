#!/usr/bin/env python3
"""Record a complex local Spring workflow, verify its effects, then stop the target JVM."""
import argparse
import base64
import copy
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
import zipfile
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def request(url, payload=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["X-ReDebug-Token"] = token
    req = urllib.request.Request(url, data=None if payload is None else json.dumps(payload).encode(), headers=headers)
    try:
        response = OPENER.open(req, timeout=10)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        body = response.read().decode()
        try:
            parsed = json.loads(body) if body else None
        except ValueError:
            parsed = body
        return response.status, parsed


def await_ready(url, target, log):
    deadline = time.monotonic() + 40
    while time.monotonic() < deadline:
        if target.poll() is not None:
            raise AssertionError("Application exited:\n" + log.read_text())
        try:
            if request(url)[0] == 200:
                return
        except (OSError, ValueError):
            pass
        time.sleep(0.2)
    raise AssertionError("Application startup timed out:\n" + log.read_text())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--skip-build", action="store_true")
    args = parser.parse_args()
    version = next(line.split("=", 1)[1].strip() for line in (ROOT / "gradle.properties").read_text().splitlines() if line.startswith("pluginVersion="))
    if not args.skip_build:
        subprocess.run([str(ROOT / "gradlew"), ":agent:fatAgentJar", "--offline"], cwd=ROOT, check=True)
        subprocess.run(["mvn", "-q", "-f", "sample-app/pom.xml", "-DskipTests", "package"], cwd=ROOT, check=True)
    agent = ROOT / f"agent/build/libs/redebug-agent-{version}-all.jar"
    sample_version = ET.parse(ROOT / "sample-app/pom.xml").getroot().find("{http://maven.apache.org/POM/4.0.0}version").text
    app = ROOT / f"sample-app/target/redebug-sample-app-{sample_version}.jar"
    assert agent.is_file() and app.is_file(), "Build the Agent and sample application first"
    output = Path(tempfile.mkdtemp(prefix="redebug-complex-"))
    recordings = output / "recordings"
    recordings.mkdir()
    log = output / "application.log"
    http_port = int(os.environ.get("REDEBUG_COMPLEX_HTTP_PORT", "18182"))
    control_port = int(os.environ.get("REDEBUG_COMPLEX_CONTROL_PORT", "63353"))
    base = f"http://127.0.0.1:{http_port}"
    control = f"http://127.0.0.1:{control_port}"
    token = "redebug-complex-local-test"
    encode = lambda text: base64.urlsafe_b64encode(text.encode()).decode().rstrip("=")
    options = (f"output64={encode(str(recordings))};include64={encode('com.github.redebug.sample')};"
               f"port={control_port};token={token};stackMode=trace;maxEvents=200000;maxRecordingBytes=33554432;asyncWaitMillis=10000")
    database = "jdbc:h2:" + str(output / "orders")
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if "JAVA_HOME" in os.environ else "java"
    command = [java, f"-javaagent:{agent}={options}", "-jar", str(app), f"--server.port={http_port}",
               f"--redebug.scenario.database={database}"]
    with log.open("w") as stream:
        target = subprocess.Popen(command, cwd=ROOT / "sample-app", stdout=stream, stderr=subprocess.STDOUT)
    try:
        await_ready(base + "/ping", target, log)
        original = {"customer": {"id": "customer-42", "tier": "GOLD", "address": {"city": "Shanghai", "region": "EAST"}},
                    "items": [{"sku": "BOOK", "quantity": 2}, {"sku": "KEYBOARD", "quantity": 1}, {"sku": "MOUSE", "quantity": 2}],
                    "coupon": "SAVE10", "recursionDepth": 3, "failureStage": "NONE"}
        cases = [("success", {}, 200, 1, 1), ("coupon-fallback", {"coupon": "UNKNOWN"}, 200, 2, 2),
                 ("after-persist", {"failureStage": "AFTER_PERSIST"}, 500, 3, 3),
                 ("async-failure", {"failureStage": "ASYNC_RISK"}, 500, 3, 3),
                 ("before-persist", {"failureStage": "BEFORE_PERSIST"}, 500, 3, 4),
                 ("invalid-quantity", {"items": [{"sku": "BOOK", "quantity": 0}]}, 400, 3, 4)]
        for name, changes, expected, rows, requests in cases:
            body = copy.deepcopy(original)
            body.update(changes)
            assert request(control + "/arm", {}, token)[0] == 200
            status, result = request(base + "/debug-scenarios/orders", body)
            assert status == expected, (name, status, result)
            if name == "success":
                assert result["subtotalCents"] == 67500 and result["discountCents"] == 8775 and result["totalCents"] == 58725, result
            if name == "coupon-fallback":
                assert len(result["warnings"]) == 1 and result["totalCents"] == 65475, result
            effects = request(base + "/debug-scenarios/effects")[1]
            assert effects == {"databaseRows": rows, "carrierHttpRequests": requests}, (name, effects)
            print(f"PASS {name}: HTTP {status}, effects={effects}", flush=True)
        deadline = time.monotonic() + 15
        while len(list(recordings.glob("*/recording.json"))) < len(cases) and time.monotonic() < deadline:
            time.sleep(0.2)
        paths = sorted(path.parent for path in recordings.glob("*/recording.json"))
        assert len(paths) == len(cases), ("Missing recordings", paths)
        for path in paths:
            manifest = json.loads((path / "recording.json").read_text())
            assert not manifest.get("truncated"), (path, manifest.get("truncationReason"))
            assert manifest.get("async", {}).get("timedOut", 0) == 0, path
        calls = [json.loads(line) for path in paths for line in (path / "calls.jsonl").read_text().splitlines() if line]
        snapshots = [json.loads(line) for path in paths for line in (path / "snapshots.jsonl").read_text().splitlines() if line]
        assert sum(call.get("methodName") == "recursiveDiscount" and call.get("kind") == "CALL_START" for call in calls) >= 8
        assert any(call.get("kind") == "CALL_THROW" for call in calls)
        threads = {call.get("threadId") for call in calls if call.get("kind") == "CALL_START"}
        assert len(threads) >= 3, threads
        assert any(value.get("name") == "runningTotal" for frame in snapshots for value in frame.get("variables", []))
        assert any(value.get("name") == "state" for frame in snapshots for value in frame.get("variables", []))
        destination = ROOT / "sample-app/redebug-recordings"
        destination.mkdir(exist_ok=True)
        for path in paths:
            shutil.copytree(path, destination / path.name)
        print(f"PASS recording: {len(paths)} requests, {len(snapshots)} snapshots, {len(threads)} thread IDs", flush=True)
        (output / "verification.json").write_text(json.dumps({"databaseUrl": database, "databaseRows": 3, "carrierHttpRequests": 4,
            "recordings": [str(destination / path.name) for path in paths]}, indent=2))
    finally:
        target.terminate()
        try:
            target.wait(timeout=10)
        except subprocess.TimeoutExpired:
            target.kill()
            target.wait(timeout=5)
    # The file database remains inspectable after JVM exit; this reads it without changing business rows.
    with zipfile.ZipFile(app) as bundle:
        nested = next(name for name in bundle.namelist() if name.startswith("BOOT-INF/lib/h2-") and name.endswith(".jar"))
        driver = output / "h2.jar"
        driver.write_bytes(bundle.read(nested))
    checked = subprocess.run([java, "-cp", str(driver), "org.h2.tools.Shell", "-url", database + ";IFEXISTS=TRUE;ACCESS_MODE_DATA=r", "-user", "", "-password", "",
                              "-sql", "SELECT COUNT(*) AS ORDER_COUNT FROM scenario_orders"], text=True, capture_output=True, check=True)
    lines = [line.strip() for line in checked.stdout.splitlines()]
    assert "ORDER_COUNT" in lines and lines[lines.index("ORDER_COUNT") + 1] == "3", checked.stdout
    print("PASS target stopped; file database still has 3 committed orders", flush=True)
    print("Evidence: " + str(output), flush=True)
    print("IDEA recordings: " + str(ROOT / "sample-app/redebug-recordings"), flush=True)


if __name__ == "__main__":
    main()
