#!/usr/bin/env python3
"""Randomize fresh-JVM before/after comparisons for sampled and full line capture."""
import argparse
from collections import Counter
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import random
import statistics
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("recording_benchmark", Path(__file__).with_name("benchmark-recording.py"))
benchmark = importlib.util.module_from_spec(spec)
spec.loader.exec_module(benchmark)


def snapshot_signatures(directory, mode):
    result = Counter()
    for path in directory.glob(f"{mode}-*/recordings/*/snapshots.jsonl"):
        with path.open(encoding="utf-8") as stream:
            rows = [{"line": row["line"], "variables": row["variables"]}
                    for row in (json.loads(line) for line in stream if line.strip())]
        data = json.dumps(rows, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode()
        result[hashlib.sha256(data).hexdigest()] += 1
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--before", type=Path, required=True)
    parser.add_argument("--after", type=Path, required=True)
    parser.add_argument("--app", type=Path, required=True)
    parser.add_argument("--rounds", type=int, default=6)
    parser.add_argument("--requests", type=int, default=40)
    parser.add_argument("--warmup", type=int, default=10)
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--loop-iterations", type=int, default=100)
    parser.add_argument("--seed", type=int, default=262)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if min(args.rounds, args.requests, args.workers, args.loop_iterations) < 1 or args.warmup < 0 or args.loop_iterations > 10000:
        parser.error("counts must be positive, warmup non-negative and iterations <= 10000")
    artifacts = {"before": args.before.resolve(), "after": args.after.resolve()}
    app = args.app.resolve()
    if not all(path.is_file() for path in [*artifacts.values(), app]):
        parser.error("both Agent JARs and the sample application JAR must exist")
    if args.output:
        args.output.mkdir(parents=True, exist_ok=False)
        output = args.output.resolve()
    else:
        output = Path(tempfile.mkdtemp(prefix="redebug-sampling-ab-"))
    for variant in artifacts:
        (output / variant).mkdir()
    args.workload = "loop"
    jobs = [(variant, mode, round_number) for variant in artifacts for mode in ("sampled", "lines")
            for round_number in range(args.rounds)]
    random.Random(args.seed).shuffle(jobs)
    results = []
    for variant, mode, round_number in jobs:
        result = benchmark.run(mode, round_number, args, output / variant, artifacts[variant], app)
        result["agent_variant"] = variant
        results.append(result)
        print(json.dumps(result), flush=True)
        (output / "results.json").write_text(json.dumps(results, indent=2) + "\n")
    summary = {}
    for variant in artifacts:
        summary[variant] = {}
        for mode in ("sampled", "lines"):
            rows = [row for row in results if row["agent_variant"] == variant and row["mode"] == mode]
            summary[variant][mode] = {"rounds": len(rows),
                "median_requests_per_second": round(statistics.median(row["requests_per_second"] for row in rows), 2),
                "median_p95_latency_ms": round(statistics.median(row["latency_ms"]["p95"] for row in rows), 3),
                "median_process_cpu_ms": (round(statistics.median(row["process_cpu_ms"] for row in rows), 3)
                    if all(row["process_cpu_ms"] is not None for row in rows) else None),
                "median_allocated_bytes_surviving_threads": (round(statistics.median(row["allocated_bytes_surviving_threads"] for row in rows))
                    if all(row["allocated_bytes_surviving_threads"] is not None for row in rows) else None),
                "gc_collections_per_round": [row["gc_collections"] for row in rows],
                "gc_ms_per_round": [row["gc_ms"] for row in rows]}
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if os.environ.get("JAVA_HOME") else "java"
    equivalence = {}
    for mode in ("sampled", "lines"):
        old = snapshot_signatures(output / "before", mode)
        new = snapshot_signatures(output / "after", mode)
        equivalence[mode] = {"before_recordings": sum(old.values()), "after_recordings": sum(new.values()),
                             "line_and_variables_equal": old == new}
        if not old or old != new:
            raise AssertionError(f"Before/after recorded line and variable content differs for {mode}")
    metadata = {"java_version": subprocess.check_output([java, "-version"], stderr=subprocess.STDOUT, text=True).strip(),
                "agent_sha256": {key: hashlib.sha256(path.read_bytes()).hexdigest() for key, path in artifacts.items()},
                "sample_app_sha256": hashlib.sha256(app.read_bytes()).hexdigest(),
                "requests_per_round": args.requests, "warmup_per_round": args.warmup,
                "workers": args.workers, "loop_iterations": args.loop_iterations, "seed": args.seed,
                "summary": summary, "snapshot_equivalence": equivalence,
                "limits": "Fresh JVMs in randomized order; local synthetic load; uncontrolled OS cache and host activity. Allocations include only threads present at both measurements; CPU/GC include recording drain and metrics collection."}
    (output / "summary.json").write_text(json.dumps(metadata, indent=2) + "\n")
    print("SUMMARY", json.dumps(summary), flush=True)
    print("Evidence:", output)


if __name__ == "__main__":
    main()
