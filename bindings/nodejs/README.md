# Barleader for Node.js

Node.js 22+ on Linux (glibc 2.34+) or macOS 15+ on x64 and ARM64, and
Windows x64. No JVM, build tools or runtime npm dependencies are needed.

```sh
npm install barleader
```

```js
import { write, read, close } from 'barleader';

try {
  const image = await write('QR_CODE', 'Zażółć 🍋', 5);
  const hits = await read(image, { formats: ['QR_CODE'], findAll: true });
  for (const hit of hits) console.log(hit.format, hit.text, hit.corners);
} finally {
  await close();
}
```

CommonJS and TypeScript are supported. Pass an object containing pixels
(Buffer or Uint8Array, one grayscale byte per pixel, black is zero), width,
height and optional stride in bytes. Read modes are quick, fast (default)
and aggressive. timeoutMs is a soft budget, with zero using the mode default.
A miss yields an empty array. Write accepts a BarcodeType name, text of up
to 8192 UTF-8 bytes within format limits, and scale 1..512. The result
includes quiet zones. Images are limited to 32 megapixels.

Calls run in order on a worker thread. Input is copied before dispatch.
Await calls or bound concurrency when processing many large images.
Use close() to drain requests and release the worker, which is recreated
on demand. An idle worker does not keep your program running.

An active native read can delay shutdown even if you call `process.exit()`.
For time-sensitive programs set `timeoutMs` on each read and await `close()`
before exiting. The budget is approximate and excludes time in the queue.

## Read an image file

Install the optional image decoder with `npm install sharp`. Flattening
onto white keeps dark bars visible on transparent PNGs.

```js
import sharp from 'sharp';
import { read, close } from 'barleader';

try {
  const { data, info } = await sharp('label.png')
    .rotate()
    .flatten({ background: '#fff' })
    .greyscale()
    .raw()
    .toBuffer({ resolveWithObject: true });
  const image = { pixels: data, width: info.width, height: info.height };
  for (const hit of await read(image, { timeoutMs: 1000 }))
    console.log(hit.format, hit.text);
} finally {
  await close();
}
```

The single package includes binaries for all five targets. Installation
can succeed on Alpine Linux (musl) and Windows ARM64, but native calls
require glibc 2.34+ on Linux or an x64 Node.js process on Windows.
