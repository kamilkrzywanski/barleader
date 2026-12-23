export interface GrayImage {
  pixels: Uint8Array;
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
export function read(image: GrayImage, options?: ReadOptions): Promise<Barcode[]>;
export function write(format: string, text: string, scale?: number): Promise<GrayImage>;
/** Drain pending requests and release the worker. A subsequent call starts a new one. */
export function close(): Promise<void>;
