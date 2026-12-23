// SPDX-License-Identifier: Apache-2.0
'use strict';
const { Worker } = require('node:worker_threads');
const { isUint8Array } = require('node:util/types');

// One native context per worker. Only outstanding calls keep the event loop alive.
let current;
function start() {
  const worker = new Worker(require.resolve('./worker.js'));
  const pending = new Map();
  const state = { worker, pending, sequence: 0 };
  function failed(error) {
    if (state === current) current = undefined;
    for (const { reject } of pending.values()) reject(error);
    pending.clear();
  }
  worker.on('error', failed);
  worker.on('exit', code => failed(new Error('Barleader worker exited with code ' + code)));
  worker.on('message', ({ id, result, error }) => {
    const { resolve, reject } = pending.get(id);
    pending.delete(id);
    if (!pending.size && current === state) worker.unref();
    if (error) reject(new Error(error));
    else resolve(result);
  });
  return state;
}

function request(message, transfer = []) {
  const state = current ??= start();
  return new Promise((resolve, reject) => {
    const id = ++state.sequence;
    state.worker.postMessage({ ...message, id }, transfer);
    state.pending.set(id, { resolve, reject });
    state.worker.ref();
  });
}

function integer(n, min, max = 2147483647) {
  return Number.isInteger(n) && n >= min && n <= max;
}

function formatName(name) {
  if (typeof name !== 'string' || !/^[A-Z][A-Z0-9_]*$/.test(name))
    throw new TypeError('Expected a barcode format name');
  return name;
}

exports.read = async function read({ pixels, width, height, stride = width }, options = {}) {
  const { mode = 'fast', formats, findAll = false, timeoutMs = 0 } = options;
  const code = ['fast', 'quick', 'aggressive'].indexOf(mode);
  if (!isUint8Array(pixels) || !integer(width, 1) || !integer(height, 1) ||
      !integer(stride, width) || width * height > 32000000 ||
      (height - 1) * stride + width > pixels.length)
    throw new RangeError('Invalid grayscale image or stride');
  if (code < 0 || !integer(timeoutMs, 0) || typeof findAll !== 'boolean')
    throw new TypeError('Invalid read options');
  if (formats !== undefined && (!Array.isArray(formats) || !formats.length))
    throw new TypeError('Expected a non-empty array of formats');
  const filter = formats === undefined ? '' : Array.from(formats, formatName).join(',');
  // Copy visible rows only. Never transfer or detach the caller's backing buffer.
  const data = new Uint8Array(width * height);
  if (stride === width) data.set(pixels.subarray(0, data.length));
  else for (let y = 0; y < height; y++)
    data.set(pixels.subarray(y * stride, y * stride + width), y * width);
  return request({ op: 'read', data, width, height, code, findAll, timeoutMs, filter }, [data.buffer]);
};

exports.write = async function write(format, text, scale = 4) {
  if (typeof text !== 'string' || !text.isWellFormed() || !text.length ||
      Buffer.byteLength(text) > 8192 || !integer(scale, 1, 512))
    throw new RangeError('Expected 1..8192 bytes of UTF-8 and scale 1..512');
  return request({ op: 'write', format: formatName(format), text, scale });
};

exports.close = function close() {
  if (!current) return Promise.resolve();
  const { worker } = current;
  current = undefined;
  return new Promise((resolve, reject) => {
    worker.once('exit', code => code ? reject(new Error('Barleader shutdown failed')) : resolve());
    worker.ref();
    worker.postMessage({ op: 'close' });
  });
};
