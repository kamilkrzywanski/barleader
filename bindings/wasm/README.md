# Barleader for the browser

[Try the live demo](https://kamilkrzywanski.github.io/barleader/) with the example photos or your own image.

Reads QR Code, Micro QR, Data Matrix, Aztec, PDF417, Code 128, Code 39, EAN and
UPC in the browser, and Code 93, ITF, Codabar and GS1 DataBar when asked. This is
the Java reader compiled to WebAssembly. Pictures stay on the user's device.

```sh
npm install barleader-wasm
```

```js
import { read } from 'barleader-wasm';

input.addEventListener('change', async () => {
  const hits = await read(input.files[0], { findAll: true });
  for (const hit of hits) console.log(hit.format, hit.text, hit.corners);
});
```

`read` takes one of these:

- a `Blob` or `File`, which the browser decodes,
- `ImageData` or an object with `data`, `width` and `height`: four bytes a
  pixel, RGBA. Transparent pixels count as white,
- grayscale `pixels` with `width`, `height` and an optional `stride` in bytes:
  one byte a pixel, black is zero.

Options are `mode` (`quick`, `fast` or `aggressive`), `formats`, `findAll` and
`timeoutMs`, a soft budget where zero means the default of the mode. A miss gives
an empty array. Images are limited to 32 megapixels.
`read` copies pixels and options before it returns, so you can reuse the buffer
for the next camera frame at once.

## Use a worker

The scan blocks the thread that calls `read`, from a few milliseconds to
seconds for a large picture in aggressive mode. Call it from a module worker to
keep the page responsive. The [demo](demo) does that.

## Browsers

The WebAssembly build needs garbage collection and the final exception handling
instructions: Chrome and Edge 137, Safari 18.4, or a recent Firefox. Elsewhere
`read` loads a JavaScript build of the same reader, which takes two to three
times as long. So it does under a Content Security Policy whose `script-src`
lacks `'unsafe-eval'`. `'wasm-unsafe-eval'` is not enough, because the runtime
of the WebAssembly build also creates functions from text. The first read downloads one of them, about 450 KB with gzip.

The package finds its files with `new URL(..., import.meta.url)` and `import()`.
Without a bundler, load `index.js` as a module with its folder beside it.

## Differences from the Java library

- It reads on one thread and does not write barcodes.
- Text in East Asian character sets uses the browser's decoder. It knows some
  vendor characters that the Java reader returns as U+FFFD.
- The JavaScript build can place corners differently.

On a server use the [barleader](../nodejs/README.md) package, which runs native
code. This one also works in Node.js 22, but cannot decode image files there.
