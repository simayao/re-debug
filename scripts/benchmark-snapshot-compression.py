#!/usr/bin/env python3
"""Compare independent compressed snapshot blocks and lossless field deltas.

This is an offline format experiment. It reads existing recordings and never changes them;
its JSON report contains aggregate measurements, not captured values or file paths.
"""
import argparse
import bisect
import json
import math
from pathlib import Path
import random
import time
import zlib


def encode(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False).encode("utf-8")


def blocks(recordings, size):
    for recording in recordings:
        for start in range(0, len(recording), size):
            yield recording[start:start + size]


def delta_encode(rows):
    previous = {}
    result = []
    for row in rows:
        result.append({"set": {key: value for key, value in row.items()
                               if key not in previous or encode(previous[key]) != encode(value)},
                       "del": [key for key in previous if key not in row]})
        previous = row
    return result


def delta_decode(deltas):
    previous = {}
    rows = []
    for delta in deltas:
        current = previous.copy()
        for key in delta["del"]:
            del current[key]
        current.update(delta["set"])
        rows.append(current)
        previous = current
    return rows


def percentile(values, fraction):
    return sorted(values)[max(0, math.ceil(len(values) * fraction) - 1)]


def measure(recordings, size, use_delta, samples, seed):
    source_blocks = list(blocks(recordings, size))
    start = time.perf_counter_ns()
    encoded = [zlib.compress(encode(delta_encode(row) if use_delta else row), level=6)
               for row in source_blocks]
    encode_ms = (time.perf_counter_ns() - start) / 1_000_000
    # Validate all blocks, not just the timed random samples.
    for original, block in zip(source_blocks, encoded):
        decoded = json.loads(zlib.decompress(block))
        if use_delta:
            decoded = delta_decode(decoded)
        if encode(decoded) != encode(original):
            raise ValueError("Compression experiment failed its lossless round trip")
    randomizer = random.Random(seed)
    ends = []
    for block in source_blocks:
        ends.append(len(block) + (ends[-1] if ends else 0))
    probes = [randomizer.randrange(ends[-1]) for _ in range(samples)]
    timings = []
    for probe in probes:
        block_index = bisect.bisect_right(ends, probe)
        row_index = probe - (ends[block_index - 1] if block_index else 0)
        start = time.perf_counter_ns()
        rows = json.loads(zlib.decompress(encoded[block_index]))
        if use_delta:
            rows = delta_decode(rows)
        row = rows[row_index]
        timings.append((time.perf_counter_ns() - start) / 1_000_000)
        if encode(row) != encode(source_blocks[block_index][row_index]):
            raise ValueError("Random access returned a different snapshot")
    return {
        "block_size": size,
        "encoding": "field_delta_zlib" if use_delta else "json_zlib",
        "blocks": len(encoded),
        "compressed_bytes": sum(map(len, encoded)),
        "estimated_index_bytes": len(encoded) * 16,
        "encode_ms": round(encode_ms, 3),
        "random_lookup_samples": samples,
        "random_lookup_median_ms": round(percentile(timings, .5), 4),
        "random_lookup_p95_ms": round(percentile(timings, .95), 4),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path, help="snapshots.jsonl, a recording directory, or its parent")
    parser.add_argument("--block-sizes", default="32,128,512")
    parser.add_argument("--max-frames", type=int, default=100000)
    parser.add_argument("--samples", type=int, default=300)
    parser.add_argument("--seed", type=int, default=262)
    parser.add_argument("--output", type=Path, help="write a new aggregate JSON report; existing files are not overwritten")
    args = parser.parse_args()
    sizes = [int(item) for item in args.block_sizes.split(",")]
    if args.max_frames < 1 or args.samples < 1 or not sizes or any(size < 1 for size in sizes):
        parser.error("block sizes, max frames, and samples must be positive")
    paths = [args.input] if args.input.is_file() else sorted(args.input.rglob("snapshots.jsonl"))
    if not paths:
        parser.error("no snapshots.jsonl files found")
    recordings, count, raw_bytes = [], 0, 0
    for path in paths:
        rows = []
        with path.open("rb") as source:
            for line in source:
                if not line.strip():
                    continue
                row = json.loads(line)
                if not isinstance(row, dict):
                    raise ValueError("Snapshot row must be a JSON object")
                rows.append(row)
                raw_bytes += len(line)
                count += 1
                if count >= args.max_frames:
                    break
        if rows:
            recordings.append(rows)
        if count >= args.max_frames:
            break
    if not count:
        parser.error("no snapshots found")
    # Canonical JSON is the common uncompressed baseline for both experimental encodings.
    canonical_bytes = sum(len(encode(row)) + 1 for recording in recordings for row in recording)
    results = [measure(recordings, size, delta, args.samples, args.seed)
               for size in sizes for delta in (False, True)]
    report = {"recordings": len(recordings), "frames": count, "source_jsonl_bytes": raw_bytes,
              "canonical_jsonl_bytes": canonical_bytes, "results": results,
              "limitations": "Python zlib in-memory experiment; 16-byte per-block index estimate; not a production file format or Java performance benchmark."}
    rendered = json.dumps(report, indent=2, ensure_ascii=False) + "\n"
    if args.output:
        with args.output.open("x", encoding="utf-8") as destination:
            destination.write(rendered)
    print(rendered, end="")


if __name__ == "__main__":
    main()
