import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / "benchmark-snapshot-compression.py"
spec = importlib.util.spec_from_file_location("snapshot_benchmark", SCRIPT)
benchmark = importlib.util.module_from_spec(spec)
spec.loader.exec_module(benchmark)


class SnapshotBenchmarkTest(unittest.TestCase):
    def test_delta_preserves_json_types_removed_keys_and_nested_changes(self):
        rows = [
            {"value": True, "remove": None, "nested": {"value": [1, "汉字"]}},
            {"value": 1, "nested": {"value": [1, "汉字"]}},
            {"value": 1.0, "nested": {"value": [2, "汉字"]}},
            {"value": False, "nested": {"value": [2, "汉字"]}},
        ]
        changes = benchmark.delta_encode(rows)
        self.assertIn("value", changes[1]["set"])
        self.assertIn("value", changes[2]["set"])
        self.assertIn("remove", changes[1]["del"])
        decoded = benchmark.delta_decode(changes)
        self.assertEqual(benchmark.encode(rows), benchmark.encode(decoded))
        self.assertIs(type(decoded[1]["value"]), int)
        self.assertIs(type(decoded[2]["value"]), float)

    def test_report_contains_aggregates_without_snapshot_values(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            recording = root / "recording"
            recording.mkdir()
            (recording / "snapshots.jsonl").write_text(
                '{"snapshotId":1,"variables":[{"name":"private", "value":"secret-example"}]}\n'
                '{"snapshotId":2,"variables":[]}\n', encoding="utf-8")
            report = root / "report.json"
            subprocess.run([sys.executable, str(SCRIPT), str(root), "--block-sizes", "1,2",
                            "--samples", "10", "--output", str(report)], check=True, stdout=subprocess.PIPE)
            text = report.read_text(encoding="utf-8")
            self.assertNotIn("secret-example", text)
            parsed = json.loads(text)
            self.assertEqual(parsed["frames"], 2)
            self.assertEqual(len(parsed["results"]), 4)


if __name__ == "__main__":
    unittest.main()
