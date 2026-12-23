// SPDX-License-Identifier: Apache-2.0
import assert from 'node:assert/strict';
import { read, write, close } from 'barleader';

try {
  for (const [format, text] of [['QR_CODE', 'Zażółć 🍋'], ['QR_CODE', 'ab\0cd'],
    ['EAN_13', '5901234123457'], ['DATA_MATRIX', 'hello'], ['CODE_128', 'AB123']]) {
    const image = await write(format, text);
    const [hit] = await read(image, { formats: [format], timeoutMs: 5000 });
    assert.equal(hit.text, text);
    assert.equal(hit.format, format);
    assert.ok(hit.raw instanceof Uint8Array && hit.raw.length && hit.corners.length);
    assert.equal(image.pixels.length, image.width * image.height);
  }
  const qr = await write('QR_CODE', 'abc');
  const { width, height } = qr;
  const stride = width + 5;
  const pixels = Buffer.alloc(stride * height - 5);
  for (let y = 0; y < height; y++)
    pixels.set(qr.pixels.subarray(y * width, (y + 1) * width), y * stride);
  assert.equal((await read({ width, height, stride, pixels }, { findAll: true }))[0].text, 'abc');
  assert.deepEqual(await read(qr, { mode: 'quick', formats: ['EAN_13'] }), []);
  assert.deepEqual(await read({ width: 100, height: 100, pixels: new Uint8Array(10000) }), []);
  await assert.rejects(read({ ...qr, stride: width + 1 }));
  await assert.rejects(read(qr, { formats: ['QR_CODE\0'] }));
  await assert.rejects(write('EAN_13', 'xyz'));
  await assert.rejects(write('QR_CODE', 'big', 512));
  await assert.rejects(write('QR_CODE', '\ud800'));
  const jobs = Array.from({ length: 10 }, () => read(qr));
  const drained = close();
  for (const [hit] of await Promise.all(jobs)) assert.equal(hit.text, 'abc');
  await drained;
  assert.equal((await read(qr))[0].text, 'abc');
  console.log('npm consumer passed');
} finally {
  await close();
}
