// SPDX-License-Identifier: Apache-2.0
// Moves TeaVM's output to dist and puts the licence texts beside it.
import { copyFileSync, mkdirSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { gzipSync } from 'node:zlib';

rmSync('dist', { recursive: true, force: true });
mkdirSync('dist');
for (const file of ['barleader.wasm', 'fallback.js']) copyFileSync(`target/teavm/${file}`, `dist/${file}`);

// The package always hands the runtime the module's bytes. Without this change bundlers for
// the browser stop at the import of a Node.js module that the runtime never reaches.
const runtime = readFileSync('target/teavm/runtime.js', 'utf8');
const patched = runtime.replace(/import\((["'])node:fs\/promises\1\)/g, 'Promise.reject(new Error("no file system"))');
if (patched === runtime || patched.includes('node:')) throw new Error('The TeaVM runtime changed. Check its use of Node.js modules.');
writeFileSync('dist/runtime.js', patched);

copyFileSync('../../LICENSE', 'LICENSE');
writeFileSync('NOTICE', `${readFileSync('../../NOTICE', 'utf8').trimEnd()}

This package is compiled with TeaVM (https://teavm.org), Copyright Alexey Andreev and contributors,
Apache License 2.0, and contains its runtime and the parts of its Java class library that the reader
uses. That library includes code from Apache Harmony, Copyright The Apache Software Foundation.
`);
for (const file of ['barleader.wasm', 'runtime.js', 'fallback.js']) {
  const packed = gzipSync(readFileSync(`dist/${file}`), { level: 9 }).length;
  console.log(`${file}: ${statSync(`dist/${file}`).size} bytes, ${packed} with gzip`);
}
