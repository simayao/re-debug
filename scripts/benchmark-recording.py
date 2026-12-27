#!/usr/bin/env python3
"""Run isolated Spring Boot request-load comparisons against a local sample app.

Reports process CPU, GC, before/after heap, and allocation for threads present at both
measurements. No external application or endpoint is contacted.
"""
import argparse
import base64
import concurrent.futures
import hashlib
import json
import math
import os
from pathlib import Path
import random
import statistics
import socket
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
TOKEN = "redebug-local-benchmark"
OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def request(url, method="GET", headers=None, payload=None):
    req = urllib.request.Request(url, data=payload, method=method, headers=headers or {})
    try:
        response = OPENER.open(req, timeout=40)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        return response.status, response.read()


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def await_value(operation, process, log, timeout=60):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise RuntimeError(f"Sample JVM exited; inspect {log}")
        try:
            value = operation()
            if value:
                return value
        except (OSError, ValueError):
            pass
        time.sleep(.05)
    raise TimeoutError(f"Timed out; inspect {log}")


def difference(before, after, key):
    first, last = before.get(key), after.get(key)
    return None if first is None or last is None or last < first else last - first


def allocation_delta(before, after):
    first, last = before.get("threadAllocatedBytes", {}), after.get("threadAllocatedBytes", {})
    common = first.keys() & last.keys()
    if not common:
        return None, 0
    # Thread IDs that appear only once cannot be attributed safely to this interval.
    return sum(max(0, last[key] - first[key]) for key in common), len(common)


def percentile(values, fraction):
    return sorted(values)[max(0, math.ceil(len(values) * fraction) - 1)]


def run(mode, round_number, args, output, agent, app):
    run_dir = output / f"{mode}-{round_number}"
    run_dir.mkdir()
    recordings = run_dir / "recordings"
    port = free_port()
    base = f"http://127.0.0.1:{port}"
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if os.environ.get("JAVA_HOME") else "java"
    command = [java, "-Xms256m", "-Xmx512m", "-XX:+UseG1GC"]
    if mode != "baseline":
        encode = lambda value: base64.urlsafe_b64encode(str(value).encode()).decode().rstrip("=")
        options = (f"output64={encode(recordings)};include64={encode('com.github.redebug.sample')};"
                   f"port=0;token={TOKEN};maxConcurrentRecordings={args.workers};admissionPolicy=wait;minFreeDiskBytes=0")
        if mode == "methods":
            options += ";captureMode=methods"
        if mode == "sampled":
            options += ";lineSnapshotInterval=10"
        command.append(f"-javaagent:{agent}={options}")
    command += ["-jar", str(app), f"--server.port={port}", "--server.address=127.0.0.1", "--redebug.benchmark.enabled=true"]
    log = run_dir / "application.log"
    with log.open("w") as stream:
        process = subprocess.Popen(command, cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
    try:
        await_value(lambda: request(base + "/ping")[0] == 200, process, log)
        control, headers = None, None
        if mode != "baseline":
            endpoint = await_value(lambda: next(iter((recordings / ".agents").glob("*.properties")), None), process, log)
            properties = dict(line.split("=", 1) for line in endpoint.read_text().splitlines() if line and not line.startswith("#"))
            control = "http://127.0.0.1:" + properties["port"]
            headers = {"X-ReDebug-Token": TOKEN, "X-ReDebug-Instance": properties["instance"]}
        def send(index):
            start = time.perf_counter_ns()
            if args.workload == "filelist":
                payload = json.dumps({"path": f"/benchmark-{index}"}).encode()
                status, body = request(base + "/filelist", "POST", {"Content-Type": "application/json"}, payload)
            else:
                status, body = request(base + f"/benchmark/loop?iterations={args.loop_iterations}")
            elapsed = (time.perf_counter_ns() - start) / 1_000_000
            parsed = json.loads(body)
            expected = (parsed.get("path") == f"/benchmark-{index}" if args.workload == "filelist" else
                        parsed.get("total") == sum((i * 3) % 97 for i in range(args.loop_iterations)))
            if status != 200 or not expected:
                raise AssertionError(f"Unexpected sample response: status={status}")
            return elapsed
        def status():
            code, payload = request(control + "/status", headers=headers)
            if code != 200:
                raise RuntimeError(f"Agent status returned {code}")
            return json.loads(payload)
        with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
            list(pool.map(send, range(args.warmup)))
            if mode not in ("baseline", "idle"):
                filters = {**headers, "X-ReDebug-Method": "POST" if args.workload == "filelist" else "GET",
                           "X-ReDebug-Path": "/filelist" if args.workload == "filelist" else "/benchmark/loop"}
                code, body = request(control + "/start", "POST", filters)
                if code != 200:
                    raise RuntimeError(f"Could not start recording: HTTP {code} {body.decode(errors='replace')}")
            code, body = request(base + "/benchmark/metrics")
            if code != 200:
                raise RuntimeError("Benchmark metrics endpoint unavailable; rebuild sample-app")
            before = json.loads(body)
            load_start = time.perf_counter()
            latencies = list(pool.map(send, range(args.warmup, args.warmup + args.requests)))
            load_seconds = time.perf_counter() - load_start
            drain_start = time.perf_counter()
            final_status = None
            if mode not in ("baseline", "idle"):
                def complete():
                    current = status()
                    if current.get("failedRecordings", 0) or current.get("state") == "failed":
                        raise RuntimeError(f"Recording failed: {current.get('lastError', '')}")
                    return current if current.get("completedRecordings") == args.requests and current.get("inFlight") == 0 else None
                final_status = await_value(complete, process, log)
            drain_seconds = time.perf_counter() - drain_start
            code, body = request(base + "/benchmark/metrics")
            if code != 200:
                raise RuntimeError("Could not read final JVM metrics")
            after = json.loads(body)
        allocated, threads = allocation_delta(before, after)
        result = {"mode": mode, "round": round_number, "workload": args.workload,
                  "requests": args.requests, "workers": args.workers,
                  "load_seconds": round(load_seconds, 4), "drain_seconds": round(drain_seconds, 4),
                  "requests_per_second": round(args.requests / load_seconds, 2),
                  "latency_ms": {"p50": round(percentile(latencies, .5), 3), "p95": round(percentile(latencies, .95), 3),
                                 "p99": round(percentile(latencies, .99), 3)},
                  "process_cpu_ms": None if difference(before, after, "processCpuNanos") is None
                      else round(difference(before, after, "processCpuNanos") / 1_000_000, 3),
                  "allocated_bytes_surviving_threads": allocated, "allocation_threads": threads,
                  "heap_before_bytes": before.get("heapUsedBytes"), "heap_after_bytes": after.get("heapUsedBytes"),
                  "gc_collections": difference(before, after, "gcCollections"), "gc_ms": difference(before, after, "gcMillis")}
        if final_status is not None:
            if final_status.get("skippedAdmissions", 0) or final_status.get("timedOutAdmissions", 0):
                raise AssertionError("Requests were dropped or timed out during recording")
            manifests = list(recordings.glob("*/recording.json"))
            if len(manifests) != args.requests or any(json.loads(path.read_text()).get("truncated") for path in manifests):
                raise AssertionError("Recording count or completeness differs from the workload")
            result["recording_bytes"] = sum(path.stat().st_size for manifest in manifests
                                            for path in manifest.parent.iterdir() if path.is_file())
            request(control + "/stop", "POST", headers)
        return result
    finally:
        process.terminate()
        try:
            process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--requests", type=int, default=60)
    parser.add_argument("--warmup", type=int, default=15)
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--rounds", type=int, default=2)
    parser.add_argument("--seed", type=int, default=262)
    parser.add_argument("--workload", choices=("filelist", "loop"), default="filelist")
    parser.add_argument("--loop-iterations", type=int, default=100)
    parser.add_argument("--modes", default="baseline,idle,methods,sampled,lines",
                        help="comma-separated subset of baseline,idle,methods,sampled,lines")
    parser.add_argument("--agent", type=Path, help="Agent JAR to measure; defaults to the current build")
    parser.add_argument("--app", type=Path, help="sample Spring Boot JAR; defaults to the current build")
    parser.add_argument("--output", type=Path, help="new evidence directory; defaults to a temporary directory")
    args = parser.parse_args()
    if min(args.requests, args.workers, args.rounds, args.loop_iterations) < 1 or args.warmup < 0 or args.loop_iterations > 10000:
        parser.error("requests, workers and rounds must be positive; warmup cannot be negative")
    modes = args.modes.split(",")
    if not modes or len(set(modes)) != len(modes) or any(mode not in ("baseline", "idle", "methods", "sampled", "lines") for mode in modes):
        parser.error("modes must be a non-repeating subset of baseline,idle,methods,sampled,lines")
    version = next(line.split("=", 1)[1].strip() for line in (ROOT / "gradle.properties").read_text().splitlines()
                   if line.startswith("pluginVersion="))
    app_version = ET.parse(ROOT / "sample-app/pom.xml").getroot().find("{http://maven.apache.org/POM/4.0.0}version").text
    agent = (args.agent or ROOT / f"agent/build/libs/redebug-agent-{version}-all.jar").resolve()
    app = (args.app or ROOT / f"sample-app/target/redebug-sample-app-{app_version}.jar").resolve()
    if not agent.is_file() or not app.is_file():
        parser.error("build the Agent and sample-app first")
    if args.output:
        args.output.mkdir(parents=True, exist_ok=False)
        output = args.output.resolve()
    else:
        output = Path(tempfile.mkdtemp(prefix="redebug-runtime-benchmark-"))
    jobs = [(mode, repeat) for mode in modes for repeat in range(args.rounds)]
    random.Random(args.seed).shuffle(jobs)
    results = []
    for mode, repeat in jobs:
        result = run(mode, repeat, args, output, agent, app)
        results.append(result)
        print(json.dumps(result), flush=True)
        (output / "results.json").write_text(json.dumps(results, indent=2) + "\n")
    summary = {}
    for mode in modes:
        rows = [row for row in results if row["mode"] == mode]
        summary[mode] = {"rounds": len(rows),
            "median_requests_per_second": round(statistics.median(row["requests_per_second"] for row in rows), 2),
            "median_p95_latency_ms": round(statistics.median(row["latency_ms"]["p95"] for row in rows), 3),
            "median_process_cpu_ms": (round(statistics.median(row["process_cpu_ms"] for row in rows), 3)
                if all(row["process_cpu_ms"] is not None for row in rows) else None),
            "median_allocated_bytes_surviving_threads": (round(statistics.median(row["allocated_bytes_surviving_threads"] for row in rows))
                if all(row["allocated_bytes_surviving_threads"] is not None for row in rows) else None),
            "gc_collections_per_round": [row["gc_collections"] for row in rows],
            "gc_ms_per_round": [row["gc_ms"] for row in rows]}
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if os.environ.get("JAVA_HOME") else "java"
    metadata = {"java_version": subprocess.check_output([java, "-version"], stderr=subprocess.STDOUT, text=True).strip(),
                "agent_sha256": hashlib.sha256(agent.read_bytes()).hexdigest(),
                "sample_app_sha256": hashlib.sha256(app.read_bytes()).hexdigest(),
                "requests_per_round": args.requests, "warmup_per_round": args.warmup,
                "workers": args.workers, "seed": args.seed, "workload": args.workload, "modes": modes,
                "loop_iterations": args.loop_iterations if args.workload == "loop" else None, "summary": summary,
                "limits": "Local synthetic sample, fresh JVMs and uncontrolled OS cache. Allocations include only surviving thread IDs; heap is before/after, not peak; CPU/GC include recording drain and metrics collection."}
    (output / "summary.json").write_text(json.dumps(metadata, indent=2) + "\n")
    print("SUMMARY", json.dumps(summary), flush=True)
    print("Evidence:", output)
    print("Limits: local synthetic sample, fresh JVMs, uncontrolled OS cache; allocation includes only surviving thread IDs,"
          " heap is before/after, not peak; CPU/GC include recording drain and metrics collection.")


if __name__ == "__main__":
    main()
