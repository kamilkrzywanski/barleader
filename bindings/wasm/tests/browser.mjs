// SPDX-License-Identifier: Apache-2.0
// Opens browser.html in a browser without a window and waits for its report:
// node tests/browser.mjs google-chrome, or firefox.
import { spawn } from 'node:child_process';
import { createReadStream, existsSync, mkdtempSync, rmSync, statSync } from 'node:fs';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { extname, join, normalize } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('..', import.meta.url));
const types = {
  '.html': 'text/html', '.js': 'text/javascript', '.mjs': 'text/javascript', '.wasm': 'application/wasm',
  '.css': 'text/css', '.svg': 'image/svg+xml', '.png': 'image/png', '.jpg': 'image/jpeg'
};
const browser = process.argv[2] ?? 'google-chrome';
const profile = mkdtempSync(join(tmpdir(), 'barleader-'));
const sent = [];
let child;

function finish(code) {
  child?.kill();
  setTimeout(() => {
    rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 });
    process.exit(code);
  }, 1000);
}

const server = createServer((request, response) => {
  if (request.method === 'POST') {
    const parts = [];
    request.on('data', part => parts.push(part)).on('end', () => {
      response.end();
      const report = JSON.parse(Buffer.concat(parts).toString());
      console.log(JSON.stringify(report, null, 1));
      const { wasm, engine, published, fallback, blob, damaged, policies, demo, error } = report;
      const engines = policies?.map(p => (p.read ? p.engine : 'none')).join();
      finish(!error && demo && wasm && engine === 'wasm' && blob && damaged && engines === 'wasm,js,js,wasm'
        && [published, fallback].every(r => r.hits && !r.failures.length) ? 0 : 1);
    });
    return;
  }
  const { pathname, searchParams } = new URL(request.url, 'http://localhost');
  if (pathname === '/sent') {
    response.end(JSON.stringify(sent));
    return;
  }
  const file = join(root, normalize(decodeURIComponent(pathname)));
  if (!file.startsWith(root) || !existsSync(file) || !statSync(file).isFile()) {
    response.writeHead(404).end();
    return;
  }
  sent.push(pathname);
  response.setHeader('Content-Type', types[extname(file)] ?? 'application/octet-stream');
  const policy = searchParams.get('policy');
  if (policy) response.setHeader('Content-Security-Policy', policy);
  createReadStream(file).pipe(response);
});

server.listen(0, '127.0.0.1', () => {
  const page = `http://127.0.0.1:${server.address().port}/tests/browser.html`;
  const options = browser.includes('firefox')
    ? ['--headless', '--no-remote', '--profile', profile, page]
    : ['--headless=new', '--disable-gpu', '--no-first-run', `--user-data-dir=${profile}`, page];
  child = spawn(browser, options, { stdio: 'ignore' });
  child.on('error', error => {
    console.error(error.message);
    finish(1);
  });
  setTimeout(() => {
    console.error(`No report from ${browser} in 4 minutes`);
    finish(1);
  }, 240000).unref();
});
