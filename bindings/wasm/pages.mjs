// SPDX-License-Identifier: Apache-2.0
// Assemble just the browser entry point, its assets and the demo. All URLs are
// relative so the files work under /barleader/ and the browser tests' subpath.
import { copyFileSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';

const site = 'target/pages';
const pom = readFileSync('../../pom.xml', 'utf8');
const version = pom.match(/<artifactId>barleader<\/artifactId>\s*<version>([^<]+)<\/version>/)?.[1];
if (!version || !/^[\w.-]+$/.test(version)) throw new Error('Missing Barleader version');

rmSync(site, { recursive: true, force: true });
mkdirSync(site + '/reader/dist', { recursive: true });
mkdirSync(site + '/examples');
const html = readFileSync('demo/index.html', 'utf8');
writeFileSync(site + '/index.html', html.replace('{{version}}', version));
for (const name of ['demo.js', 'worker.js', 'style.css', 'mark.svg', 'ticket.svg'])
  copyFileSync('demo/' + name, site + '/' + name);
for (const name of ['index.js', 'core.js', 'dist/barleader.wasm', 'dist/runtime.js', 'dist/fallback.js'])
  copyFileSync(name, site + '/reader/' + name);
for (const name of ['LICENSE', 'NOTICE']) copyFileSync(name, site + '/' + name + '.txt');

// Copy the original photos unchanged. See the credits in demo/index.html.
const examples = {
  'qr.png': 'official/qrcode-2/fix-traceline.png',
  'ean.jpg': 'artelab/Dataset2/Foto(542).jpg',
  'matrix.png': 'official/datamatrix-3/dm-7.png',
  'aztec.png': 'official/aztec-2/05.png'
};
for (const [name, path] of Object.entries(examples))
  copyFileSync('../../src/test/resources/' + path, site + '/examples/' + name);
