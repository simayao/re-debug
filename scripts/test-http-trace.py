#!/usr/bin/env python3
"""Verify automatic HTTP trace propagation against two isolated Spring Boot JVMs."""
import argparse
import base64
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import urllib.parse
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("multi_process", Path(__file__).with_name("test-multi-process.py"))
common = importlib.util.module_from_spec(spec)
spec.loader.exec_module(common)
TOKEN = "http-trace-integration"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--lazy", action="store_true")
    args = parser.parse_args()
    version = next(line.split("=", 1)[1].strip() for line in (ROOT / "gradle.properties").read_text().splitlines()
                   if line.startswith("pluginVersion="))
    app_version = ET.parse(ROOT / "sample-app/pom.xml").getroot().find("{http://maven.apache.org/POM/4.0.0}version").text
    agent = ROOT / f"agent/build/libs/redebug-agent-{version}-all.jar"
    app = ROOT / f"sample-app/target/redebug-sample-app-{app_version}.jar"
    assert agent.is_file() and app.is_file(), "Build Agent and sample-app first"
    output = Path(tempfile.mkdtemp(prefix="redebug-http-trace-"))
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if "JAVA_HOME" in os.environ else "java"
    processes, logs, bases, controls = [], [], [], []
    encode = lambda value: base64.urlsafe_b64encode(value.encode()).decode().rstrip("=")
    try:
        for i in range(2):
            port = common.free_port()
            bases.append(f"http://127.0.0.1:{port}")
            options = (f"output64={encode(str(output))};include64={encode('com.github.redebug.sample')};"
                       f"port=0;token={TOKEN};propagateHttpTrace=true;runName64={encode('Trace service ' + str(i))}")
            if args.lazy:
                options += ";startupMode=lazy"
            log = (output / f"service-{i}.log").open("w")
            logs.append(log)
            processes.append(subprocess.Popen([java, f"-javaagent:{agent}={options}", "-jar", str(app), f"--server.port={port}"],
                                              stdout=log, stderr=subprocess.STDOUT))
        common.await_value(lambda: len(list(output.glob(".agents/*.properties"))) == 2, processes)
        endpoints = {}
        for file in output.glob(".agents/*.properties"):
            fields = dict(line.split("=", 1) for line in file.read_text().splitlines() if line and not line.startswith("#"))
            endpoints[int(fields["pid"])] = ("http://127.0.0.1:" + fields["port"],
                {"X-ReDebug-Token": TOKEN, "X-ReDebug-Instance": fields["instance"]})
        for process, base in zip(processes, bases):
            common.await_value(lambda: common.request(base + "/ping")[0] == 200, processes)
            controls.append(endpoints[process.pid])
        for control, headers in controls:
            if args.lazy:
                assert common.request(control + "/prepare", "POST", headers)[0] == 200
                def ready():
                    state = json.loads(common.request(control + "/status", headers=headers)[1])
                    assert state["preparation"]["phase"] != "failed", state
                    return state["preparation"]["phase"] == "ready"
                common.await_value(ready, processes)
            assert common.request(control + "/start", "POST", headers)[0] == 200

        def drain():
            for control, headers in controls:
                common.await_value(lambda: json.loads(common.request(control + "/status", headers=headers)[1])["inFlight"] == 0, processes)

        def hop(client, inbound=None, explicit=None):
            before = set(output.glob("*/recording.json"))
            params = {"target": bases[1] + "/trace/echo", "client": client}
            if explicit:
                params["existing"] = explicit
            status, body = common.request(bases[0] + "/trace/hop?" + urllib.parse.urlencode(params),
                                          headers={"traceparent": inbound} if inbound else {})
            assert status == 200, (client, status, body, output)
            echoed = json.loads(body)
            assert echoed["method"] == "POST" and echoed["body"] == "trace-probe-汉字" and echoed["custom"] == "preserved", echoed
            drain()
            manifests = [json.loads(file.read_text()) for file in set(output.glob("*/recording.json")) - before]
            assert len(manifests) == 2, (client, manifests, output)
            parent = next(item for item in manifests if item["service"]["processId"] == str(processes[0].pid))
            child = next(item for item in manifests if item["service"]["processId"] == str(processes[1].pid))
            if explicit:
                assert echoed["traceparent"] == explicit
                assert child["httpTrace"]["traceId"] == explicit[3:35]
                assert child["httpTrace"]["parentSpanId"] == explicit[36:52]
            else:
                assert parent["correlationId"] == child["correlationId"]
                assert parent["httpTrace"]["spanId"] == child["httpTrace"]["parentSpanId"]
                assert echoed["traceparent"].split("-")[1:3] == [parent["httpTrace"]["traceId"], parent["httpTrace"]["spanId"]]
            if inbound:
                assert parent["httpTrace"]["traceId"] == inbound[3:35]
                assert parent["httpTrace"]["parentSpanId"] == inbound[36:52]
            return manifests

        results = []
        incoming = "00-0123456789abcdef0123456789abcdef-1111111111111111-00"
        explicit = "00-fedcba9876543210fedcba9876543210-2222222222222222-01"
        for client in ["url", "jdk", "jdkAsync", "spring"]:
            results.extend(hop(client))
            results.extend(hop(client, inbound=incoming))
            results.extend(hop(client, explicit=explicit))
        # Stopping the upstream recorder must prevent header injection on its unrecorded request.
        assert common.request(controls[0][0] + "/stop", "POST", controls[0][1])[0] == 200
        status, body = common.request(bases[0] + "/trace/hop?" + urllib.parse.urlencode({"target": bases[1] + "/trace/echo", "client": "jdk"}))
        assert status == 200 and json.loads(body)["traceparent"] == "null"
        drain()
        for control, headers in controls:
            assert common.request(control + "/stop", "POST", headers)[0] == 200
            state = json.loads(common.request(control + "/status", headers=headers)[1])
            assert state["failedRecordings"] == 0 and state["bufferedBytes"] == 0, state
            assert state["instrumentation"]["failures"] == 0, state
        (output / "acceptance.json").write_text(json.dumps({"mode": "lazy" if args.lazy else "eager", "linkedCases": 8,
            "preservedHeaderCases": 4, "unrecordedNotInjected": True, "recordings": results}, ensure_ascii=False, indent=2))
        print("PASS: URLConnection, JDK sync/async and Spring HTTP; 8 linked cases, 4 explicit headers preserved; bodies/methods/headers unchanged; unrecorded request not injected.")
        print("Evidence:", output)
    finally:
        for process in processes:
            if process.poll() is None:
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
