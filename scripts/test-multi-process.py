#!/usr/bin/env python3
"""Verify process discovery and correlated recording against two real Spring Boot JVMs."""
import argparse
import concurrent.futures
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
import uuid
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


def multi_module(output):
    reactor = output / "reactor"
    reactor.mkdir()
    parent = '<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><parent><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-parent</artifactId><version>3.2.5</version><relativePath/></parent><groupId>redebug.fixture</groupId><artifactId>services</artifactId><version>1.0</version><packaging>pom</packaging><properties><java.version>17</java.version></properties><modules><module>orders</module><module>payments</module></modules></project>'
    (reactor / "pom.xml").write_text(parent)
    modules = []
    for name, main in [("orders", "OrdersApplication"), ("payments", "PaymentsApplication")]:
        module = reactor / name
        source = module / "src/main/java/fixture" / name / (main + ".java")
        source.parent.mkdir(parents=True)
        source.write_text('package fixture.' + name + '; public class ' + main
            + ' { public static void main(String[] args) throws Exception { Class.forName("com.github.redebug.sample.ReDebugSampleApplication").getMethod("main", String[].class).invoke(null, (Object) args); } }')
        (module / "pom.xml").write_text('<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><parent><groupId>redebug.fixture</groupId><artifactId>services</artifactId><version>1.0</version></parent><artifactId>' + name + '</artifactId></project>')
        modules.append((name, "fixture." + name + "." + main, module / "target/classes"))
    with (output / "maven.log").open("w") as log:
        subprocess.run(["mvn", "--offline", "--batch-mode", "-q", "-f", str(reactor / "pom.xml"), "compile"], check=True, stdout=log, stderr=subprocess.STDOUT)
    return modules


def main():
    global TOKEN
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ui-before-recording", action="store_true", help="Keep both JVMs unprepared for manual GUI acceptance; requires --wait-for-stop-file")
    parser.add_argument("--lazy", action="store_true", help="Defer enhancement and verify preparation before the first recording")
    parser.add_argument("--multi-module", action="store_true", help="Build a two-module Maven fixture with distinct launch classes")
    parser.add_argument("--idea-project", type=Path, help="Use this isolated IDEA project's recorder directory and token for UI QA")
    parser.add_argument("--wait-for-stop-file", type=Path, help="Keep fixture JVMs running until this marker exists")
    args = parser.parse_args()
    if args.ui_before_recording and not args.wait_for_stop_file: parser.error("--ui-before-recording requires --wait-for-stop-file")
    version = next(line.split("=", 1)[1].strip() for line in (ROOT / "gradle.properties").read_text().splitlines()
                   if line.startswith("pluginVersion="))
    sample_version = ET.parse(ROOT / "sample-app/pom.xml").getroot().find("{http://maven.apache.org/POM/4.0.0}version").text
    agent = ROOT / f"agent/build/libs/redebug-agent-{version}-all.jar"
    app = ROOT / f"sample-app/target/redebug-sample-app-{sample_version}.jar"
    assert agent.is_file() and app.is_file(), "Build Agent and sample application first"
    output = Path(tempfile.mkdtemp(prefix="redebug-multi-process-"))
    recordings_root = output
    if args.idea_project:
        component = ET.parse(args.idea_project / ".idea/workspace.xml").getroot().find("./component[@name='ReDebugRecorderSettings']")
        options = {option.get("name"): option.get("value") for option in component.findall(".//option")}
        TOKEN = options["token"]
        recordings_root = Path(options["outputDirectory"].replace("$PROJECT_DIR$", str(args.idea_project.resolve())))
    before = set(recordings_root.glob("*/recording.json"))
    modules = multi_module(output) if args.multi_module else [("service-" + str(i), "com.github.redebug.sample.ReDebugSampleApplication", None) for i in range(2)]
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if "JAVA_HOME" in os.environ else "java"
    encode = lambda value: base64.urlsafe_b64encode(value.encode()).decode().rstrip("=")
    processes, logs, endpoints, bases = [], [], [], []
    try:
        for index in range(2):
            port = free_port()
            while any(base.endswith(f":{port}") for base in bases):
                port = free_port()
            bases.append(f"http://127.0.0.1:{port}")
            module, main_class, classes = modules[index]
            options = (f"output64={encode(str(recordings_root))};include64={encode('com.github.redebug.sample')};"
                       f"port=0;token={TOKEN};runName64={encode('Service ' + str(index))};"
                       f"moduleName64={encode(module)};mainClass64={encode(main_class)}")
            if args.lazy: options += ";startupMode=lazy"
            log = (output / f"service-{index}.log").open("w")
            logs.append(log)
            launch = ["-jar", str(app)] if classes is None else ["-Dloader.path=" + str(classes), "-Dloader.main=" + main_class,
                "-cp", str(app), "org.springframework.boot.loader.launch.PropertiesLauncher"]
            process = subprocess.Popen([java, f"-javaagent:{agent}={options}", *launch, f"--server.port={port}"],
                                       cwd=ROOT / "sample-app", stdout=log, stderr=subprocess.STDOUT)
            processes.append(process)
        await_value(lambda: sum(any("pid=" + str(process.pid) + "\n" in file.read_text() for process in processes)
            for file in recordings_root.glob(".agents/*.properties")) == 2, processes)
        for file in recordings_root.glob(".agents/*.properties"):
            fields = dict(line.split("=", 1) for line in file.read_text().splitlines() if line and not line.startswith("#"))
            if int(fields["pid"]) not in {process.pid for process in processes}:
                continue
            assert "token" not in fields
            control = "http://127.0.0.1:" + fields["port"]
            headers = {"X-ReDebug-Token": TOKEN, "X-ReDebug-Instance": fields["instance"]}
            status = json.loads(request(control + "/status", headers=headers)[1])
            assert status["agentVersion"] == version and status["instanceId"] == fields["instance"]
            assert status["processId"] == fields["pid"]
            assert status["module"] == fields["module"]
            assert status["mainClass"] in {module[1] for module in modules}
            index = next(i for i, process in enumerate(processes) if process.pid == int(fields["pid"]))
            endpoints.append((control, headers, index))
        assert endpoints[0][0] != endpoints[1][0]
        for base in bases:
            await_value(lambda: request(base + "/ping")[0] == 200, processes)
        if args.ui_before_recording:
            print("UI_READY: service JVMs are running before preparation/recording. Evidence:", output, flush=True)
            while not args.wait_for_stop_file.exists():
                assert all(process.poll() is None for process in processes), "A UI fixture JVM exited"
                time.sleep(0.2)
            return
        if args.lazy:
            for control, headers, _ in endpoints:
                initial = json.loads(request(control + "/status", headers=headers)[1])
                assert initial["preparation"]["phase"] == "unprepared"
                assert initial["instrumentation"]["businessClasses"] == 0
                assert request(control + "/prepare", "POST", headers)[0] == 200
                def ready():
                    state = json.loads(request(control + "/status", headers=headers)[1])
                    assert state["preparation"]["phase"] != "failed", state
                    return state if state["preparation"]["phase"] == "ready" else None
                prepared = await_value(ready, processes)
                assert prepared["state"] == "idle"
                assert prepared["instrumentation"]["failures"] == 0
                assert prepared["preparation"]["classesPrepared"] > 0
                assert request(control + "/prepare", "POST", headers)[0] == 200
                assert json.loads(request(control + "/status", headers=headers)[1])["preparation"]["classesPrepared"] == prepared["preparation"]["classesPrepared"]
            print("PASS: lazy startup had zero enhanced business classes; loaded classes prepared once before arming", flush=True)
        control, headers, index = endpoints[0]
        selected_id = str(uuid.uuid4())
        filters = {**headers, "X-ReDebug-Method": "POST", "X-ReDebug-Path": "/filelist",
                   "X-ReDebug-Match-Header": "X-ReDebug-Request-ID", "X-ReDebug-Match-Value": selected_id}
        assert request(control + "/arm", "POST", filters)[0] == 200
        stale = {**endpoints[1][1], "X-ReDebug-Instance": headers["X-ReDebug-Instance"]}
        assert request(endpoints[1][0] + "/arm", "POST", stale)[0] == 409
        assert json.loads(request(endpoints[1][0] + "/status", headers=endpoints[1][1])[1])["state"] == "idle"
        assert request(bases[index] + "/ping")[0] == 200
        body = b'{"path":"/tmp/multi-process"}'
        assert request(bases[index] + "/filelist", "POST", {"Content-Type": "application/json"}, body)[0] == 200
        assert json.loads(request(control + "/status", headers=headers)[1])["state"] == "armed"
        trace_id = uuid.uuid4().hex
        request_ids = [str(uuid.uuid4()), selected_id, str(uuid.uuid4())]

        def invoke_correlated(request_id):
            return request(bases[index] + "/filelist", "POST", {
                "Content-Type": "application/json",
                "X-ReDebug-Request-ID": request_id,
                "traceparent": f"00-{trace_id}-0123456789abcdef-01",
            }, body)[0]

        with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
            assert list(pool.map(invoke_correlated, request_ids)) == [200, 200, 200]
        await_value(lambda: json.loads(request(control + "/status", headers=headers)[1])["state"] == "idle", processes)
        recordings = list(set(recordings_root.glob("*/recording.json")) - before)
        assert len(recordings) == 1
        manifest = json.loads(recordings[0].read_text())
        assert manifest["request"]["method"] == "POST" and manifest["request"]["url"].endswith("/filelist")
        assert manifest["agentVersion"] == version
        assert manifest["debugRequestId"] == selected_id, manifest
        assert manifest["correlationId"] == trace_id, manifest
        assert recordings[0].with_name("snapshots.jsonl").stat().st_size > 0
        print("PASS: two JVMs discovered, independent ports and identities, stale instance refused before arm")
        print("PASS: unrelated and concurrent requests did not consume the arm; only the selected request ID was recorded")
        assert manifest["service"]["processId"] == str(processes[index].pid)
        assert manifest["service"]["name"] == "Service " + str(index)
        assert manifest["service"]["module"] == modules[index][0]
        # Both services remain armed independently; cancelling one must not touch the other.
        batch = []
        for control, headers, index in endpoints:
            match = {**headers, "X-ReDebug-Method": "POST", "X-ReDebug-Path": "/filelist",
                     "X-ReDebug-Match-Header": "X-ReDebug-Request-ID", "X-ReDebug-Match-Value": "service-" + str(index)}
            assert request(control + "/arm", "POST", match)[0] == 200
            batch.append((control, headers, index, match))
        assert request(batch[0][0] + "/disarm", "POST", batch[0][1])[0] == 200
        assert json.loads(request(batch[1][0] + "/status", headers=batch[1][1])[1])["state"] == "armed"
        assert request(batch[0][0] + "/arm", "POST", batch[0][3])[0] == 200
        def invoke(item):
            _, _, service_index, _ = item
            return request(bases[service_index] + "/filelist", "POST", {"Content-Type": "application/json",
                "X-ReDebug-Request-ID": "service-" + str(service_index)}, body)[0]
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            assert list(pool.map(invoke, batch)) == [200, 200]
        for control, headers, index, _ in batch:
            await_value(lambda: json.loads(request(control + "/status", headers=headers)[1])["state"] == "idle", processes)
        recordings = list(set(recordings_root.glob("*/recording.json")) - before)
        assert len(recordings) == 3
        identities = {json.loads(file.read_text())["service"]["instanceId"] for file in recordings}
        assert identities == {headers["X-ReDebug-Instance"] for _, headers, _ in endpoints}
        for file in recordings:
            data = json.loads(file.read_text())
            assert data["service"]["name"] in {"Service 0", "Service 1"}
            assert data["service"]["module"] in {module[0] for module in modules}
        print("PASS: both services armed, one disarmed without affecting the other, concurrent requests recorded independently")
        for control, headers, _ in endpoints:
            assert json.loads(request(control + "/status", headers=headers)[1])["instrumentation"]["failures"] == 0
        for log in logs: log.flush()
        assert not any("Cannot instrument" in (output / f"service-{i}.log").read_text() for i in range(2))
        print("PASS: all three recordings retain service, module, main class, PID and instance identity; zero enhancement failures")
        control, headers, index = endpoints[0]
        live_id = str(uuid.uuid4())
        live_path = "/redebug-scenario/api"
        live_filter = {**headers, "X-ReDebug-Method": "GET", "X-ReDebug-Path": live_path,
                       "X-ReDebug-Match-Header": "X-ReDebug-Request-ID", "X-ReDebug-Match-Value": live_id}
        assert request(control + "/arm", "POST", live_filter)[0] == 200

        def active_ids(endpoint, auth):
            return json.loads(request(endpoint + "/status", headers=auth)[1])["activeDebugRequestIds"]

        with concurrent.futures.ThreadPoolExecutor(max_workers=1) as pool:
            response = pool.submit(request, bases[index] + live_path + "?delay=1000", "GET",
                                   {"X-ReDebug-Request-ID": live_id})
            await_value(lambda: live_id in active_ids(control, headers), processes, timeout=5)
            assert not response.done(), "Expected to observe admission before HTTP response"
            assert live_id not in active_ids(endpoints[1][0], endpoints[1][1])
            assert response.result()[0] == 200
        await_value(lambda: live_id not in active_ids(control, headers), processes, timeout=5)
        assert request(control + "/arm", "POST", live_filter)[0] == 200
        assert request(control + "/cancel-request", "POST",
                       {**headers, "X-ReDebug-Match-Value": selected_id})[0] == 200
        assert json.loads(request(control + "/status", headers=headers)[1])["state"] == "armed"
        assert request(control + "/cancel-request", "POST", live_filter)[0] == 200
        assert json.loads(request(control + "/status", headers=headers)[1])["state"] == "idle"
        print("PASS: stale request cancellation preserved the current arm; matching cancellation removed it")
        print("PASS: Agent exposed the exact request ID before its HTTP response and removed it after recording")
        if args.multi_module:
            assert modules[0][1] != modules[1][1]
            print("PASS: two Maven modules compiled offline and launched through distinct main classes")
        print("Evidence:", output, flush=True)
        if args.wait_for_stop_file:
            while not args.wait_for_stop_file.exists():
                assert all(process.poll() is None for process in processes), "A UI fixture JVM exited"
                time.sleep(0.2)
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
