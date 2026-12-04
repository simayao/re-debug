/** CPU percentage relative to one logical CPU, so multi-core processes can exceed 100%. */
export function processCpuPercent(previous, current) {
  if (!previous || !current) return null;
  const values = [previous.processCpuTimeNanos, current.processCpuTimeNanos, previous.uptimeMillis, current.uptimeMillis];
  if (values.some(value => typeof value !== 'number' || !Number.isFinite(value) || value < 0)) return null;
  const elapsed = current.uptimeMillis - previous.uptimeMillis;
  const cpu = current.processCpuTimeNanos - previous.processCpuTimeNanos;
  if (elapsed <= 0 || cpu < 0) return null;
  return cpu / (elapsed * 1_000_000) * 100;
}
