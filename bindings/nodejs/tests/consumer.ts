import { read, write, close, type Barcode, type GrayImage } from 'barleader';

async function run(): Promise<Barcode[]> {
  const img: GrayImage = await write('QR_CODE', 'Hello');
  return read(img, { mode: 'fast', findAll: true });
}

run().finally(close);
