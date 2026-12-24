// SPDX-License-Identifier: Apache-2.0
const MAX_PIXELS = 32000000;

// A module with a struct type and a try_table. The reader needs both garbage collection and the
// final exception instructions, and an engine without them should not download it first.
const PROBE = new Uint8Array([0, 97, 115, 109, 1, 0, 0, 0, 1, 6, 2, 95, 0, 96, 0, 0, 3, 2, 1, 1,
  10, 8, 1, 6, 0, 31, 64, 0, 11, 11]);

export function supportsWasm() {
  return typeof WebAssembly === 'object' && WebAssembly.validate(PROBE);
}

async function load(wasm) {
  if (wasm && supportsWasm()) {
    const [{ load: instantiate }, bytes] = await Promise.all([import('./dist/runtime.js'), wasm()]);
    try {
      return (await instantiate(bytes)).exports;
    } catch (error) {
      // Also what a Content-Security-Policy without 'wasm-unsafe-eval' gives.
      if (!(error instanceof WebAssembly.CompileError)) throw error;
    }
  }
  return import('./dist/fallback.js');
}

function integer(n, min, max = 2147483647) {
  return Number.isInteger(n) && n >= min && n <= max;
}

function bytes(array) {
  return array instanceof Uint8Array || array instanceof Uint8ClampedArray;
}

function checkSize(width, height) {
  if (!integer(width, 1) || !integer(height, 1) || width * height > MAX_PIXELS)
    throw new RangeError(`Expected an image of 1 to ${MAX_PIXELS} pixels`);
}

async function decode(blob) {
  const bitmap = await createImageBitmap(blob);
  try {
    const { width, height } = bitmap;
    checkSize(width, height);
    const context = new OffscreenCanvas(width, height).getContext('2d', { willReadFrequently: true });
    context.drawImage(bitmap, 0, 0);
    return context.getImageData(0, 0, width, height);
  } finally {
    bitmap.close();
  }
}

/** Transparent pixels over white, or dark bars on a transparent background would disappear. */
function opaque(data) {
  let at = 3;
  while (at < data.length && data[at] === 255) at += 4;
  if (at >= data.length) return data;
  const result = new Uint8Array(data);
  for (let i = at - 3; i < result.length; i += 4) {
    const alpha = data[i + 3];
    if (alpha === 255) continue;
    const white = 255 * (255 - alpha);
    for (let c = i; c < i + 3; c++) result[c] = Math.round((data[c] * alpha + white) / 255);
    result[i + 3] = 255;
  }
  return result;
}

/** One byte of luminance a pixel without padding, or four bytes, RGBA. */
function samples(image) {
  const { pixels, data, width, height } = image;
  checkSize(width, height);
  if (pixels === undefined) {
    if (!bytes(data) || data.length !== 4 * width * height)
      throw new RangeError('Expected ImageData or four bytes a pixel');
    return opaque(data);
  }
  const { stride = width } = image;
  if (!bytes(pixels) || !integer(stride, width) || (height - 1) * stride + width > pixels.length)
    throw new RangeError('Invalid grayscale image or stride');
  if (stride === width) return pixels.subarray(0, width * height);
  const result = new Uint8Array(width * height);
  for (let y = 0; y < height; y++) result.set(pixels.subarray(y * stride, y * stride + width), y * width);
  return result;
}

/**
 * @param wasm gives the bytes of barleader.wasm; called on the first read by engines that run it.
 * Null always uses the JavaScript build.
 */
export function createReader(wasm) {
  let engine;
  return async function read(image, options = {}) {
    const { mode = 'fast', formats, findAll = false, timeoutMs = 0 } = options;
    if (!['quick', 'fast', 'aggressive'].includes(mode) || !integer(timeoutMs, 0) || typeof findAll !== 'boolean')
      throw new TypeError('Invalid read options');
    if (formats !== undefined && (!Array.isArray(formats) || !formats.length
        || !formats.every(name => typeof name === 'string' && /^[A-Z][A-Z0-9_]*$/.test(name))))
      throw new TypeError('Expected a non-empty array of format names');
    if (image === null || typeof image !== 'object') throw new TypeError('Expected an image');

    // A failed download may succeed the next time.
    engine ??= load(wasm).catch(error => {
      engine = undefined;
      throw error;
    });
    const [{ read: scan }, source] = await Promise.all([engine,
      typeof Blob === 'function' && image instanceof Blob ? decode(image) : image]);
    const input = samples(source);
    const hits = [];
    const count = scan(new Int8Array(input.buffer, input.byteOffset, input.length), source.width, source.height,
      mode, formats === undefined ? '' : formats.join(','), findAll, timeoutMs,
      (format, text, raw, orientation, confidence, xy) => {
        const corners = [];
        for (let i = 0; i < xy.length; i += 2) corners.push([xy[i], xy[i + 1]]);
        hits.push({ format, text, raw: Uint8Array.from(raw), orientation, confidence, corners });
      });
    if (count < 0) throw new TypeError(`Unknown barcode format in ${formats}`);
    return hits;
  };
}
