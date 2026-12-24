import { read, type Barcode } from 'barleader-wasm';

const file = new Blob();
const options = { mode: 'aggressive', formats: ['QR_CODE'], findAll: true, timeoutMs: 1000 } as const;
const hits: Barcode[] = await read(file, options);
await read(new ImageData(1, 1));
await read({ pixels: new Uint8Array(4), width: 2, height: 2, stride: 2 });
console.log(hits.map(({ format, text, corners: [[x, y]] }) => `${format} ${text} ${x} ${y}`));
