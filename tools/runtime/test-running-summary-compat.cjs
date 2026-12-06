'use strict';
// Execute the reviewed production module bodies with the public Zod bindings.
const fs = require('node:fs');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const [modulePath, zodPath, handlerPath] = process.argv.slice(2);
const z = require(zodPath);
const text = fs.readFileSync(modulePath, 'utf8');
const cache = { ASxG: { Ikc: z.object, YjP: z.string, PVZ: z.tuple, KCZ: z.union } };
function load(id) {
  if (cache[id]) return cache[id];
  const next = { UOvO: 'YZPM', UzaB: 'Xuve' }[id];
  const start = text.indexOf(id + ':(function') + id.length + 1;
  const end = text.indexOf('}),' + next + ':', start) + 2;
  assert(start > id.length && end > start, 'Production module boundary must match');
  const factory = vm.runInThisContext(text.slice(start, end), { filename: id + '.js' });
  const exports = {};
  factory({ exports }, exports, Object.assign(load, {
    d(target, getters, values) {
      Object.assign(target, values);
      for (const [key, get] of Object.entries(getters)) Object.defineProperty(target, key, { get });
    }
  }));
  return cache[id] = exports;
}
const schema = load('UzaB');
const cases = [
  [{ labels: ['检查文件'] }, { summary: '检查文件', past: '检查文件' }],
  [{ labels: ['检查', '已检查'] }, { summary: '检查', past: '已检查' }],
  [{ labels: ['检查', '已检查', '文件'] }, { summary: '检查 文件', past: '已检查 文件' }],
  [{ summary: '检查文件' }, { summary: '检查文件', past: '检查文件' }],
  [{ summary: '检查文件', past: '已检查文件' }, { summary: '检查文件', past: '已检查文件' }],
];
for (const [input, expected] of cases) {
  assert.deepEqual(schema.U.parse(input), expected);
  assert.deepEqual(schema.zi('call', input), { id: 'call', ...expected });
}
for (const input of [{ labels: [] }, { labels: [''] }, { labels: ['a', 'b', 'c', 'd'] },
  { labels: ['a\nb'] }, { labels: ['a'.repeat(51)] }, { summary: '' },
  { summary: 'a\nb' }, { summary: 'a'.repeat(51) }, { labels: 'text' },
  { labels: ['a'.repeat(49), 'b', 'suffix'] }]) {
  assert.equal(schema.U.safeParse(input).success, false, JSON.stringify(input));
}
assert.equal(schema.$Y.inputSchema.properties.labels.minItems, 1);
assert.equal(schema.$Y.inputSchema.properties.labels.maxItems, 3);
const handlerText = fs.readFileSync(handlerPath, 'utf8');
const marker = 'tM=t||r?';
const start = handlerText.indexOf(marker);
const end = handlerText.indexOf(';break}', start);
assert(start >= 0 && end > start);
const dispatch = new Function('t', 'r', 'd', 'v', 'U', 'tB',
  'return ' + handlerText.slice(start + 3, end));
for (const [summaryEnabled, labelsEnabled] of [[true, false], [false, true], [true, true]]) {
  for (const [input] of cases) {
    assert.equal(dispatch(summaryEnabled, labelsEnabled, schema, load('UOvO'),
      { Z: message => ({ success: false, message }) }, { arguments: input }).success, true);
  }
}
assert.equal(dispatch(false, false, schema, load('UOvO'),
  { Z: message => ({ success: false, message }) }, { arguments: cases[0][0] }).success, false);
console.log(JSON.stringify({ success: true, validCases: cases.length, invalidCases: 10,
  featureFlagCases: 16, scope: 'reviewed production summary schema, display normalization and dispatcher' }));
