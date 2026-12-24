// SPDX-License-Identifier: Apache-2.0
import { read as published } from '../index.js';
import { createReader, supportsWasm } from '../core.js';
import { parity } from './parity.mjs';
import { checkDemo } from './demo.mjs';

const load = async name => (await fetch(`../target/corpus/${name}`)).arrayBuffer();
/** The build index.js took, by the files the server has sent to this page. */
async function publishedEngine() {
  const sent = await (await fetch('/sent')).json();
  return sent.includes('/dist/fallback.js') ? 'js' : sent.includes('/dist/barleader.wasm') ? 'wasm' : 'none';
}

function frame(policy) {
  return new Promise(resolve => {
    const child = document.createElement('iframe');
    addEventListener('message', function listen({ source, data }) {
      if (source !== child.contentWindow) return;
      removeEventListener('message', listen);
      child.remove();
      resolve({ policy, ...data });
    });
    child.src = `csp.html?policy=${encodeURIComponent(policy)}`;
    document.body.append(child);
  });
}

const report = { agent: navigator.userAgent, wasm: supportsWasm() };
try {
  report.published = await parity(published, load, { exact: supportsWasm() });
  report.engine = await publishedEngine();
  report.fallback = await parity(createReader(null), load, { exact: false, shares: 4 });

  // A PNG with a transparent background, through the browser's own decoder.
  const cases = JSON.parse(new TextDecoder().decode(await load('cases.json')));
  const index = cases.findIndex(c => c.name === 'UTF-8/0');
  const { width, height, hits: [{ text }] } = cases[index];
  const pixels = new Uint8Array(await load(`${index}.bin`));
  const canvas = new OffscreenCanvas(width, height);
  const image = new ImageData(width, height);
  pixels.forEach((value, i) => { image.data[4 * i + 3] = 255 - value; });
  canvas.getContext('2d').putImageData(image, 0, 0);
  report.blob = (await published(await canvas.convertToBlob()))[0]?.text === text;

  // A module that does not compile must leave a trace here, not only a slower read.
  const engines = [];
  const damaged = createReader(async () => new Uint8Array(100), engine => engines.push(engine));
  report.damaged = (await damaged({ pixels, width, height }))[0]?.text === text && engines.join() === 'js';

  report.policies = [];
  for (const policy of ['', "script-src 'self'", "script-src 'self' 'wasm-unsafe-eval'", "script-src 'self' 'unsafe-eval'"])
    report.policies.push(await frame(policy));
  report.demo = await checkDemo();
} catch (error) {
  report.error = String(error.stack ?? error);
}
await fetch('/report', { method: 'POST', body: JSON.stringify(report) });
