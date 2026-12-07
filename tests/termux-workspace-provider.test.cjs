'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const { integrate, termuxRuntimePaths, termuxProjectParams } = require('../tools/runtime/codex-workspace-provider.cjs');

test('local Termux requests translate primary storage aliases and preserve permission scope', () => {
  const env = { CODEX_TERMUX: '1', CODEX_TERMUX_SHARED_STORAGE: '/storage/emulated/10' };
  const local = { kind: 'local' };
  const params = { cwd: '/sdcard/codex/Projects/中文 项目', approvalPolicy: 'on-request',
    sandboxPolicy: { type: 'workspaceWrite', writableRoots: ['/sdcard/codex/Projects/中文 项目', '/private/project'], networkAccess: false },
    config: { 'sandbox_workspace_write.writable_roots': ['/storage/self/primary/codex/Projects/中文 项目'],
      sandbox_workspace_write: { writable_roots: ['/sdcard/指定目录'], exclude_tmpdir_env_var: true } },
    input: [{ type: 'text', text: 'Read /sdcard/example' }] };
  const snapshot = structuredClone(params);
  for (const method of ['thread/start', 'thread/resume', 'thread/fork', 'turn/start', 'turn/steer']) {
    const actual = termuxProjectParams(method, params, local, env);
    assert.equal(actual.cwd, '/storage/emulated/10/codex/Projects/中文 项目');
    assert.deepEqual(actual.sandboxPolicy, { ...params.sandboxPolicy, writableRoots: ['/storage/emulated/10/codex/Projects/中文 项目', '/private/project'] });
    assert.deepEqual(actual.config['sandbox_workspace_write.writable_roots'], ['/storage/emulated/10/codex/Projects/中文 项目']);
    assert.deepEqual(actual.config.sandbox_workspace_write, { writable_roots: ['/storage/emulated/10/指定目录'], exclude_tmpdir_env_var: true });
    assert.equal(actual.approvalPolicy, params.approvalPolicy);
    assert.equal(actual.input, params.input);
  }
  assert.deepEqual(params, snapshot);
});

test('project normalization leaves remote hosts and unrelated requests unchanged', () => {
  const env = { CODEX_TERMUX: '1', CODEX_TERMUX_SHARED_STORAGE: '/storage/emulated/0' };
  const params = { cwd: '/sdcard/project' };
  for (const host of [{ kind: 'ssh' }, { kind: 'cloud' }, undefined])
    assert.equal(termuxProjectParams('thread/start', params, host, env), params);
  assert.equal(termuxProjectParams('thread/start', params, { kind: 'local' }, {}), params);
  assert.equal(termuxProjectParams('thread/start', params, { kind: 'local' }, { ...env, CODEX_TERMUX_SHARED_STORAGE: '/' }), params);
  for (const method of ['item/fileChange/requestApproval', 'config/value/write', 'thread/read', 'apply_patch'])
    assert.equal(termuxProjectParams(method, params, { kind: 'local' }, env), params);
});

test('project normalization preserves path components for native no-follow checks', () => {
  const env = { CODEX_TERMUX: '1', CODEX_TERMUX_SHARED_STORAGE: '/storage/emulated/0' };
  for (const cwd of ['/sdcard-other/project', '/storage/emulated/0/project', '/private/alias/project', 'relative/path'])
    assert.equal(termuxProjectParams('thread/start', { cwd }, { kind: 'local' }, env).cwd, cwd);
  assert.equal(termuxProjectParams('thread/start', { cwd: '/sdcard/link/../project' }, { kind: 'local' }, env).cwd,
    '/storage/emulated/0/link/../project');
  assert.deepEqual(termuxProjectParams('thread/resume', { threadId: 'existing' }, { kind: 'local' }, env), { threadId: 'existing' });
});

test('Termux removes the desktop REPL path even when explicitly configured', () => {
  const paths = { nodeReplPath: '/desktop/node_repl', nodeReplPathSource: 'env-override', codexCliPath: '/usr/local/bin/codex-termux' };
  assert.equal(termuxRuntimePaths(paths, {}), paths);
  assert.equal(termuxRuntimePaths(paths, { CODEX_TERMUX: '1' }).nodeReplPath, null);
  assert.equal(termuxRuntimePaths(paths, { CODEX_TERMUX: '1' }).codexCliPath, paths.codexCliPath);
  assert.equal(paths.nodeReplPath, '/desktop/node_repl');
});

test('Termux retains upstream validation without running obsolete GNU dependency checks', async () => {
  const previous = { ...process.env };
  const arch = Object.getOwnPropertyDescriptor(process, 'arch');
  const platform = Object.getOwnPropertyDescriptor(process, 'platform');
  try {
    Object.defineProperty(process, 'arch', { value: 'arm64' });
    Object.defineProperty(process, 'platform', { value: 'linux' });
    Object.assign(process.env, { CODEX_WORKSPACE_PROVIDER: '1', CODEX_TERMUX: '1', CODEX_TERMUX_PREFIX: '/data/data/com.ai.codex/env/usr' });
    let validated = 0, diagnosed = 0;
    const paths = { runtimeRoot: '/fixture/does-not-exist' };
    const status = { installed: true, problems: [] };
    const provider = integrate({
      validatePaths: async () => { validated++; return paths; },
      diagnose: async () => { diagnosed++; return status; },
      instructions: () => 'wrong Linux runtime'
    });
    assert.equal(await provider.validatePaths({ targetPlatform: 'linux', runtimeRoot: paths.runtimeRoot }), paths);
    assert.equal(await provider.diagnose({}), status);
    assert.equal(validated, 1);
    assert.equal(diagnosed, 1);
    // No runtime.json exists: obsolete native Linux checks must not run here.
    assert.match(provider.instructions({}, {}), /embedded Android Termux/);
    const failure = integrate({ validatePaths: async () => { throw Error('upstream rejected payload'); } });
    await assert.rejects(failure.validatePaths({}), /upstream rejected payload/);
  } finally {
    Object.defineProperty(process, 'arch', arch);
    Object.defineProperty(process, 'platform', platform);
    for (const key of Object.keys(process.env)) if (!(key in previous)) delete process.env[key];
    Object.assign(process.env, previous);
  }
});
