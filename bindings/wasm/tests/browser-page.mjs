// SPDX-License-Identifier: Apache-2.0
import { read as published } from '../index.js';
import { createReader, supportsWasm } from '../core.js';
import { parity } from './parity.mjs';

const load = async name => (await fetch(`../target/corpus/${name}`)).arrayBuffer();
const report = { agent: navigator.userAgent, wasm: supportsWasm() };
try {
  report.published = await parity(published, load, { exact: supportsWasm() });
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
} catch (error) {
  report.error = String(error.stack ?? error);
}
await fetch('/report', { method: 'POST', body: JSON.stringify(report) });
