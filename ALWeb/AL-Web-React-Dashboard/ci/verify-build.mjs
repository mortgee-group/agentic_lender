import { createHash } from 'node:crypto';
import { lstatSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';

// Match the dashboard's Vite output, including Rollup's URL-safe hash alphabet.
const asset = /^assets\/[A-Za-z0-9_][A-Za-z0-9_.-]*-[A-Za-z0-9_-]{8}\.(js|css)$/;

function inventory(directory) {
  if (!lstatSync(directory).isDirectory()) throw new Error(`Invalid directory: ${directory}`);
  const files = [];
  for (const name of readdirSync(directory)) {
    const path = `${directory}/${name}`;
    if (path === 'dist/assets') {
      files.push(...inventory(path));
      continue;
    }
    const stat = lstatSync(path);
    if (!stat.isFile() || stat.nlink !== 1 || !stat.size ||
        (path !== 'dist/index.html' && !asset.test(path.slice('dist/'.length)))) {
      throw new Error(`Unexpected or empty output: ${path}`);
    }
    files.push(path);
  }
  return files;
}

function checkEntry(files) {
  const html = readFileSync('dist/index.html', 'utf8');
  const body = /<body>\s*<div id="root"><\/div>\s*<\/body>\s*<\/html>\s*$/;
  if (!body.test(html) || /<base\b|<!--/i.test(html)) {
    throw new Error('Invalid dashboard entry');
  }

  // Accept only the module and stylesheet tags generated for this entry point.
  const referenced = new Set();
  const types = new Set();
  const tags = html.match(/<script\b[^>]*>\s*<\/script>|<link\b[^>]*>/gi) ?? [];
  if (tags.length !== (html.match(/<(?:script|link)\b/gi) ?? []).length) {
    throw new Error('Malformed asset tag');
  }
  for (const tag of tags) {
    const script = /^<script\s+type="module"\s+(?:crossorigin\s+)?src="([^"]+)">\s*<\/script>$/.exec(tag);
    const style = /^<link\s+rel="stylesheet"\s+(?:crossorigin\s+)?href="([^"]+)"\s*\/?>$/.exec(tag);
    const url = script?.[1] ?? style?.[1];
    const path = url?.replace(/^(?:\.\/|\/)/, '');
    const type = asset.exec(path)?.[1];
    if (!type || type !== (script ? 'js' : 'css')) throw new Error(`Invalid asset tag: ${tag}`);
    if (!files.includes(`dist/${path}`)) throw new Error(`Missing asset: ${path}`);
    referenced.add(`dist/${path}`);
    types.add(type);
  }
  if (types.size !== 2) throw new Error('Expected both JS and CSS');
  if (referenced.size !== files.length - 1) throw new Error('Unreferenced output');
}

export function verifyBuild(gitSha) {
  if (!/^[0-9a-f]{40}$/.test(gitSha)) throw new Error('Expected a lowercase 40-hex git SHA');
  const files = inventory('dist');
  checkEntry(files);

  const info = 'dist/build-info.json';
  writeFileSync(info, JSON.stringify({ gitSha }) + '\n', { flag: 'wx' });
  files.push(info);
  const lines = files.sort().map(path => {
    const digest = createHash('sha256').update(readFileSync(path)).digest('hex');
    return `${digest}  ${path}\n`;
  });
  writeFileSync('SHA256SUMS', lines.join(''), { flag: 'wx' });
}

if (import.meta.main) {
  try {
    verifyBuild(process.argv[2]);
  } catch (error) {
    console.error(`Build verification failed: ${error.message}`);
    process.exitCode = 1;
  }
}
