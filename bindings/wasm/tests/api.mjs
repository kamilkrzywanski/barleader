// SPDX-License-Identifier: Apache-2.0
// The JavaScript layer, over both builds: node tests/api.mjs
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { read as published } from 'barleader-wasm';
import { createReader, supportsWasm } from '../core.js';

const cases = JSON.parse(await readFile(new URL('../target/corpus/cases.json', import.meta.url), 'utf8'));
const index = cases.findIndex(c => c.name === 'UTF-8/0');
const { width, height, hits: [{ text }] } = cases[index];
const pixels = new Uint8Array(await readFile(new URL(`../target/corpus/${index}.bin`, import.meta.url)));
const module = () => readFile(new URL('../dist/barleader.wasm', import.meta.url));

// One symbol for each ECI assignment, shared with the test of the native engine.
const vectors = [...(await readFile(new URL('../../python/tests/test_eci.py', import.meta.url), 'utf8'))
  .matchAll(/^    \((\d+), "([0-9a-f]+)", "(.+)",\n     "([^"]+)"\)/gm)];

function render(modules) {
  const bits = Buffer.from(modules, 'base64');
  const size = 29 * 4;
  const pixels = new Uint8Array(size * size).fill(255);
  for (let y = 0; y < size; y++) for (let x = 0; x < size; x++) {
    const row = (y >> 2) - 4, column = (x >> 2) - 4, bit = row * 21 + column;
    if (row >= 0 && row < 21 && column >= 0 && column < 21 && bits[bit >> 3] >> (7 - (bit & 7)) & 1)
      pixels[y * size + x] = 0;
  }
  return { pixels, width: size, height: size };
}

async function checkEci(read) {
  assert.equal(vectors.length, 36);
  for (const [, eci, hex, text, modules] of vectors) {
    const [hit] = await read(render(modules));
    assert.equal(hit?.text, text, `ECI ${eci}`);
    assert.equal(Buffer.from(hit.raw).toString('hex'), hex, `ECI ${eci}`);
  }
}

// The two colours from ChromaTest have matching luminance. Exercise the
// browser's RGBA path, which uses the TeaVM substitute for BufferedImage.
async function checkColour(read) {
  const [, , , text, modules] = vectors.find(([, eci]) => eci === '4');
  const { pixels, width, height } = render(modules);
  const data = new Uint8Array(4 * pixels.length);
  pixels.forEach((v, i) => data.set(v ? [20, 123, 20, 255] : [220, 20, 20, 255], i * 4));
  const [hit] = await read({ data, width, height }, { mode: 'aggressive' });
  assert.equal(hit?.text, text);
}

// A camera loop hands over the same buffer and options again before the last read has finished.
async function checkReuse(read) {
  const [first, second] = [vectors[4], vectors[7]];
  for (const colour of [false, true]) {
    const image = render(first[4]);
    const gray = image.pixels;
    if (colour) {
      delete image.pixels;
      image.data = new Uint8ClampedArray(4 * gray.length).fill(255);
    }
    const show = pixels => (colour ? pixels.forEach((v, i) => image.data.fill(v, 4 * i, 4 * i + 3)) : image.pixels.set(pixels));
    const options = { formats: ['QR_CODE'] };
    show(gray.slice());
    const one = read(image, options);
    show(render(second[4]).pixels);
    const two = read(image, options);
    show(new Uint8Array(gray.length));
    options.formats[0] = 'EAN_13';
    image.width = 1;
    assert.deepEqual([(await one)[0]?.text, (await two)[0]?.text], [first[3], second[3]]);
  }
}

async function check(read) {
  // First, while the build is still loading.
  await checkReuse(read);
  await checkEci(read);
  await checkColour(read);
  const [hit] = await read({ pixels, width, height }, { formats: ['QR_CODE'] });
  assert.equal(hit.text, text);
  assert.equal(hit.format, 'QR_CODE');
  assert.equal(hit.corners.length, 4);
  assert.ok(hit.raw instanceof Uint8Array && hit.raw.length > text.length);
  assert.deepEqual(await read({ pixels, width, height }, { formats: ['EAN_13'] }), []);

  // Padding after each row, in the middle of a larger buffer.
  const stride = width + 7;
  const padded = new Uint8Array(stride * height + 5).fill(0).subarray(5);
  for (let y = 0; y < height; y++) padded.set(pixels.subarray(y * width, (y + 1) * width), y * stride);
  assert.equal((await read({ pixels: padded, width, height, stride }))[0].text, text);

  // Black modules on a transparent background, whose hidden colour is black too.
  const data = new Uint8ClampedArray(4 * pixels.length);
  pixels.forEach((value, i) => { data[4 * i + 3] = 255 - value; });
  const before = data.slice();
  assert.equal((await read({ data, width, height }))[0].text, text);
  assert.deepEqual(data, before);

  await assert.rejects(read({ pixels, width, height }, { formats: ['NOT_A_FORMAT'] }), TypeError);
  await assert.rejects(read({ pixels, width, height }, { formats: [] }), TypeError);
  await assert.rejects(read({ pixels, width, height }, { formats: Array(1) }), TypeError);
  await assert.rejects(read({ pixels, width, height }, { mode: 'slow' }), TypeError);
  await assert.rejects(read({ pixels, width, height: height + 1 }), RangeError);
  await assert.rejects(read({ data: pixels, width, height }), RangeError);
  await assert.rejects(read({ pixels, width: 0, height }), RangeError);
  await assert.rejects(read(null), TypeError);
}

const used = [];
await check(createReader(null, engine => used.push(engine)));
await check(published);
if (supportsWasm()) {
  await check(createReader(module, engine => used.push(engine)));
  // A download that failed once is tried again.
  let attempts = 0;
  const read = createReader(() => (attempts++ ? module() : Promise.reject(new Error('offline'))));
  await assert.rejects(read({ pixels, width, height }), /offline/);
  assert.equal((await read({ pixels, width, height }))[0].text, text);
}
assert.deepEqual(used, supportsWasm() ? ['js', 'wasm'] : ['js']);
console.log('api ok', supportsWasm() ? 'on both builds' : 'on the JavaScript build');
