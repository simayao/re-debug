import { test } from 'node:test';
import { strict as assert } from 'node:assert';
import { mkdtempSync, mkdirSync, copyFileSync, writeFileSync, chmodSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const original = join(dirname(fileURLToPath(import.meta.url)), '..', 'bundled-mcp.sh');
test('packaged MCP launcher uses bundled Java and preserves arguments and credentials', () => {
  const root = mkdtempSync(join(tmpdir(), 'redebug launcher '));
  try {
    const runtime = join(root, 'redebug-runtime');
    mkdirSync(join(runtime, 'bin'), { recursive: true });
    mkdirSync(join(root, 'redebug-backend', 'bin'), { recursive: true });
    const launcher = join(root, 'redebug-mcp'); copyFileSync(original, launcher); chmodSync(launcher, 0o755);
    const java = join(runtime, 'bin', 'java'); writeFileSync(java, '#!/bin/sh\nexit 0\n'); chmodSync(java, 0o755);
    const backend = join(root, 'redebug-backend', 'bin', 'redebug-mcp');
    writeFileSync(backend, '#!/bin/sh\nprintf "%s\\n" "$JAVA_HOME" "$REDEBUG_AGENT_TOKEN" "$1"\n'); chmodSync(backend, 0o755);
    const result = spawnSync(launcher, ['argument with spaces'], { encoding: 'utf8', env: { ...process.env, JAVA_HOME: '/invalid', REDEBUG_AGENT_TOKEN: 'test-token' } });
    assert.equal(result.status, 0, result.stderr);
    assert.deepEqual(result.stdout.trimEnd().split('\n'), [runtime, 'test-token', 'argument with spaces']);
  } finally { rmSync(root, { recursive: true, force: true }); }
});
