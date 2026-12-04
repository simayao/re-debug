import { test } from 'node:test';
import { strict as assert } from 'node:assert';
import { processCpuPercent } from './metrics.js';

test('reports CPU relative to one core, including multi-core usage', () => {
  const before = { uptimeMillis: 1000, processCpuTimeNanos: 100_000_000 };
  assert.equal(processCpuPercent(before, { uptimeMillis: 2000, processCpuTimeNanos: 600_000_000 }), 50);
  assert.equal(processCpuPercent(before, { uptimeMillis: 2000, processCpuTimeNanos: 2_100_000_000 }), 200);
});
test('does not report missing, stale, restarted or invalid samples', () => {
  const before = { uptimeMillis: 1000, processCpuTimeNanos: 100 };
  assert.equal(processCpuPercent(null, before), null);
  assert.equal(processCpuPercent(before, { uptimeMillis: 1000, processCpuTimeNanos: 200 }), null);
  assert.equal(processCpuPercent(before, { uptimeMillis: 500, processCpuTimeNanos: 200 }), null);
  assert.equal(processCpuPercent(before, { uptimeMillis: 1500, processCpuTimeNanos: 50 }), null);
  assert.equal(processCpuPercent(before, { uptimeMillis: 1500, processCpuTimeNanos: null }), null);
});
