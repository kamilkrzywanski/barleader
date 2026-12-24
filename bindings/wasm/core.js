// SPDX-License-Identifier: Apache-2.0
const MAX_PIXELS = 32000000;

// A module with a struct type and a try_table. The reader needs both garbage collection and the
// final exception instructions, and an engine without them should not download it first.
const PROBE = new Uint8Array([0, 97, 115, 109, 1, 0, 0, 0, 1, 6, 2, 95, 0, 96, 0, 0, 3, 2, 1, 1,
  10, 8, 1, 6, 0, 31, 64, 0, 11, 11]);

export function supportsWasm() {
  return typeof WebAssembly === 'object' && WebAssembly.validate(PROBE);
}

async function load(wasm, chosen) {
  if (wasm && supportsWasm()) {
    const [{ load: instantiate }, bytes] = await Promise.all([import('./dist/runtime.js'), wasm()]);
    try {
      const { exports } = await instantiate(bytes);
      chosen('wasm');
      return exports;
    } catch (error) {
      // A Content Security Policy may refuse to compile the module (CompileError), or the functions
      // that TeaVM's runtime builds from text (EvalError), which 'wasm-unsafe-eval' does not cover.
      if (!(error instanceof WebAssembly.CompileError || error instanceof EvalError)) throw error;
    }
  }
  const exports = await import('./dist/fallback.js');
  chosen('js');
  return exports;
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
    // The canvas gives us a private buffer. Unlike caller-provided ImageData,
    // it can be flattened in place and used directly by the reader.
    const { data } = context.getImageData(0, 0, width, height);
    return { width, height, input: flatten(data) };
  } finally {
    bitmap.close();
  }
}

/** Transparent pixels over white, or dark bars on a transparent background would disappear. */
function flatten(rgba) {
  for (let i = 0; i < rgba.length; i += 4) {
    const alpha = rgba[i + 3];
    if (alpha === 255) continue;
    const white = 255 * (255 - alpha);
    for (let c = i; c < i + 3; c++) rgba[c] = Math.round((rgba[c] * alpha + white) / 255);
    rgba[i + 3] = 255;
  }
  return rgba;
}

/** A copy of the image: one byte of luminance a pixel without padding, or four bytes, RGBA. */
function copy(image) {
  const { pixels, data, width, height } = image;
  checkSize(width, height);
  if (pixels === undefined) {
    if (!bytes(data) || data.length !== 4 * width * height)
      throw new RangeError('Expected ImageData or four bytes a pixel');
    return { width, height, input: flatten(new Uint8Array(data)) };
  }
  const { stride = width } = image;
  if (!bytes(pixels) || !integer(stride, width) || (height - 1) * stride + width > pixels.length)
    throw new RangeError('Invalid grayscale image or stride');
  const input = new Uint8Array(width * height);
  if (stride === width) input.set(pixels.subarray(0, input.length));
  else for (let y = 0; y < height; y++) input.set(pixels.subarray(y * stride, y * stride + width), y * width);
  return { width, height, input };
}

function formatName(name) {
  if (typeof name !== 'string' || !/^[A-Z][A-Z0-9_]*$/.test(name))
    throw new TypeError('Expected a barcode format name');
  return name;
}

/**
 * @param wasm gives the bytes of barleader.wasm; called on the first read by engines that run it.
 * Null always uses the JavaScript build.
 * @param chosen learns which build was loaded, wasm or js
 */
export function createReader(wasm, chosen = () => {}) {
  let engine;
  return async function read(image, options = {}) {
    const { mode = 'fast', formats, findAll = false, timeoutMs = 0 } = options;
    if (!['quick', 'fast', 'aggressive'].includes(mode) || !integer(timeoutMs, 0) || typeof findAll !== 'boolean')
      throw new TypeError('Invalid read options');
    if (formats !== undefined && (!Array.isArray(formats) || !formats.length))
      throw new TypeError('Expected a non-empty array of formats');
    const filter = formats === undefined ? '' : Array.from(formats, formatName).join(',');
    if (image === null || typeof image !== 'object') throw new TypeError('Expected an image');
    // The caller may reuse the pixels as soon as this function first waits, so copy them before.
    const source = typeof Blob === 'function' && image instanceof Blob ? decode(image) : copy(image);

    // A failed download may succeed the next time.
    engine ??= load(wasm, chosen).catch(error => {
      engine = undefined;
      throw error;
    });
    const [{ read: scan }, { width, height, input }] = await Promise.all([engine, source]);
    const hits = [];
    const count = scan(new Int8Array(input.buffer), width, height, mode, filter, findAll, timeoutMs,
      (format, text, raw, orientation, confidence, xy) => {
        const corners = [];
        for (let i = 0; i < xy.length; i += 2) corners.push([xy[i], xy[i + 1]]);
        hits.push({ format, text, raw: Uint8Array.from(raw), orientation, confidence, corners });
      });
    if (count < 0) throw new TypeError(`Unknown barcode format in ${filter}`);
    return hits;
  };
}
