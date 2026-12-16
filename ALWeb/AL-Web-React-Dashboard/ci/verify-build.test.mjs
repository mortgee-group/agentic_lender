import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { verifyBuild } from './verify-build.mjs';

const sha = '0123456789abcdef'.repeat(2) + '01234567';
const js = 'assets/index-D9_mk-5B.js';
const css = 'assets/index-ABcd1234.css';
const entry = `<!doctype html><html><head>
  <script type="module" crossorigin src="/${js}"></script>
  <link rel="stylesheet" crossorigin href="./${css}">
</head><body><div id="root"></div></body></html>`;

function fixture(t) {
  const cwd = mkdtempSync(join(tmpdir(), 'alweb-'));
  t.after(() => rmSync(cwd, { recursive: true, force: true }));
  const path = name => join(cwd, 'dist', name);
  mkdirSync(path('assets'), { recursive: true });
  writeFileSync(path('index.html'), entry);
  writeFileSync(path(js), 'console.log(1)');
  writeFileSync(path(css), 'body{}');
  function run(value = sha) {
    const previous = process.cwd();
    try {
      process.chdir(cwd);
      verifyBuild(value);
    } finally {
      process.chdir(previous);
    }
  }
  return { path, run, manifest: () => readFileSync(join(cwd, 'SHA256SUMS'), 'utf8') };
}

test('fresh builds produce identical sorted checksums including exact metadata', t => {
  const manifests = [];
  for (let i = 0; i < 2; i++) {
    const { path, run, manifest } = fixture(t);
    run();
    assert.deepEqual(JSON.parse(readFileSync(path('build-info.json'))), { gitSha: sha });
    const expected = [css, js, 'build-info.json', 'index.html'].map(name =>
      createHash('sha256').update(readFileSync(path(name))).digest('hex') + '  dist/' + name + '\n');
    assert.equal(manifest(), expected.join(''));
    manifests.push(manifest());
  }
  assert.equal(manifests[0], manifests[1]);
});

test('rejects invalid commit identities', t => {
  const { run } = fixture(t);
  for (const value of [sha.toUpperCase(), sha.slice(1), sha + '0', 'z'.repeat(40)]) {
    assert.throws(() => run(value), /git SHA/);
  }
});

test('rejects unsafe and unhashed URLs even alongside valid tags', t => {
  const { path, run } = fixture(t);
  for (const url of ['../' + js, '/assets/../' + js, '/%2e%2e/' + js, '//' + js,
    'https://example.invalid/' + js, '/assets/index.js', js + '?query', css]) {
    writeFileSync(path('index.html'), entry.replace('</head>',
      `<script type="module" src="${url}"></script></head>`));
    assert.throws(run, /Invalid asset tag/, url);
  }
});

for (const name of ['index.html', js, css]) {
  test(`rejects missing ${name}`, t => {
    const { path, run } = fixture(t);
    rmSync(path(name));
    assert.throws(run, /ENOENT|Missing asset/);
  });
  test(`rejects symlinked ${name}`, t => {
    const { path, run } = fixture(t);
    rmSync(path(name));
    symlinkSync(path(name === js ? css : js), path(name));
    assert.throws(run, /Unexpected/);
  });
}

test('rejects symlinked asset directory', t => {
  const { path, run } = fixture(t);
  rmSync(path('assets'), { recursive: true });
  symlinkSync(path('.'), path('assets'));
  assert.throws(run, /Invalid directory/);
});

test('rejects extra files and unreferenced bundles', t => {
  const { path, run } = fixture(t);
  for (const name of ['.env', js + '.map', 'assets/extra-12345678.js']) {
    writeFileSync(path(name), 'extra');
    assert.throws(run, /Unexpected|Unreferenced/);
    rmSync(path(name));
  }
});

test('rejects broken entries, base redirects and missing bundle types', t => {
  const { path, run } = fixture(t);
  for (const html of [entry.replace('root', 'missing'), entry.replace('<head>', '<head><base href="//example.invalid">'),
    entry.replace('</script>', ''), entry.replace(/<link[^>]*>/, '')]) {
    writeFileSync(path('index.html'), html);
    assert.throws(run, /Invalid dashboard entry|Malformed asset tag|Expected both/);
  }
});

test('rejects empty bundles', t => {
  const { path, run } = fixture(t);
  writeFileSync(path(js), '');
  assert.throws(run, /empty output/);
});
