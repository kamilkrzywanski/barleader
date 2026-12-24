/** Colour pixels as a canvas gives them, such as ImageData. Transparent pixels count as white. */
export interface RgbaImage {
  data: Uint8Array | Uint8ClampedArray;
  width: number;
  height: number;
}
export interface GrayImage {
  /** One byte a pixel, 0 is black. */
  pixels: Uint8Array | Uint8ClampedArray;
  width: number;
  height: number;
  /** Bytes between adjacent rows, defaulting to width. */
  stride?: number;
}
export interface ReadOptions {
  mode?: 'quick' | 'fast' | 'aggressive';
  formats?: readonly string[];
  findAll?: boolean;
  /** Soft deadline in milliseconds. 0 uses the mode default. */
  timeoutMs?: number;
}
export interface Barcode {
  text: string;
  format: string;
  raw: Uint8Array;
  orientation: number;
  confidence: number;
  corners: [number, number][];
}
/**
 * Reads the barcodes of an image. A Blob or File is decoded by the browser first, which
 * Node.js cannot do. The scan itself blocks the thread it runs on.
 */
export function read(image: Blob | RgbaImage | GrayImage, options?: ReadOptions): Promise<Barcode[]>;
