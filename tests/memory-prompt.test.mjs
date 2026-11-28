import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';
import ts from 'typescript';

// Execute the actual pure TS function without producing or reading the Android bundle.
const source = fs.readFileSync(new URL('../web/harness.ts', import.meta.url), 'utf8');
const parsed = ts.createSourceFile('harness.ts', source, ts.ScriptTarget.Latest, true);
const helper = parsed.statements.find((node) =>
  ts.isFunctionDeclaration(node) && node.name?.text === 'memoryPromptContext');
assert.ok(helper, 'memory prompt boundary must be present');
const compiled = ts.transpileModule(helper.getText(parsed), {
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
}).outputText;
const sandbox = { exports: {} };
vm.runInNewContext(compiled, sandbox);
const bounded = sandbox.exports.memoryPromptContext;

function characters(value) {
  return value.files.reduce((n, file) => n + file.summary.length, 0) +
    value.matches.reduce((n, match) => n + match.text.length, 0);
}

test('prompt whitelists summaries and matches, never legacy full text', () => {
  const result = bounded({
    global: { summary: 'Short preference', text: 'FULL_TEXT_MUST_NOT_LEAK',
      path: '/memory.md', sha256: 'full-hash', unexpected: 'NO_EXTRA_FIELDS' },
    memoryMatches: [{ scope: 'global', line: 82, endLine: 83, offset: 900,
      text: 'Relevant detail', sha256: 'full-hash', extra: 'NO_EXTRA_FIELDS' }],
  });
  assert.equal(result.files[0].summary, 'Short preference');
  assert.equal(result.matches[0].line, 82);
  assert.equal(result.matches[0].sha256, 'full-hash');
  assert.ok(!JSON.stringify(result).includes('FULL_TEXT_MUST_NOT_LEAK'));
  assert.ok(!JSON.stringify(result).includes('NO_EXTRA_FIELDS'));
});

test('all scopes and matches share a fixed content budget', () => {
  const result = bounded({
    ...Object.fromEntries(['global', 'project', 'persona'].map((scope) =>
      [scope, { summary: 's'.repeat(3000), text: 'x'.repeat(32768) }])),
    memoryMatches: Array.from({ length: 20 }, () =>
      ({ scope: 'global', text: 'm'.repeat(10000) })),
  });
  assert.equal(characters(result), 4000);
  assert.ok(result.files.every((file) => file.summary.length <= 480));
  assert.ok(result.matches.length <= 4);
  assert.ok(result.matches.every((match) => match.text.length <= 900));
});

test('missing or denied scopes cannot reappear through orphaned matches', () => {
  const result = bounded({
    global: { summary: 'allowed' },
    memoryMatches: [{ scope: 'project', text: 'DENIED' }, null],
  });
  assert.equal(result.matches.length, 0);
  assert.equal(bounded({}).files.length, 0);
  assert.equal(bounded(null).files.length, 0);
});

test('each call sees fresh input and truncation preserves supplementary characters', () => {
  const source = { global: { summary: 'old', sha256: 'old-hash' } };
  const previous = bounded(source);
  source.global = { summary: 'a'.repeat(479) + '🙂', sha256: 'new-hash' };
  const latest = bounded(source);
  assert.equal(previous.files[0].summary, 'old');
  assert.equal(latest.files[0].sha256, 'new-hash');
  assert.equal(latest.files[0].summary, 'a'.repeat(479));
  assert.ok(characters(latest) <= 4000);
});
