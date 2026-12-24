// SPDX-License-Identifier: Apache-2.0
// Runs in a frame that browser.mjs serves with a policy, and tells the page which build read a symbol.
import { createReader } from '../core.js';

const result = {};
try {
  const load = async name => (await fetch(name)).arrayBuffer();
  const cases = JSON.parse(new TextDecoder().decode(await load('../target/corpus/cases.json')));
  const index = cases.findIndex(c => c.name === 'UTF-8/0');
  const { width, height, hits: [{ text }] } = cases[index];
  const pixels = new Uint8Array(await load(`../target/corpus/${index}.bin`));
  const read = createReader(() => load('../dist/barleader.wasm'), engine => { result.engine = engine; });
  result.read = (await read({ pixels, width, height }))[0]?.text === text;
} catch (error) {
  result.error = String(error);
}
parent.postMessage(result);
