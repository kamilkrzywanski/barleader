// SPDX-License-Identifier: Apache-2.0
import { createReader } from './core.js';

export const read = createReader(async () => {
  const response = await fetch(new URL('./dist/barleader.wasm', import.meta.url));
  if (!response.ok) throw new Error(`Cannot load barleader.wasm: HTTP ${response.status}`);
  return response.arrayBuffer();
});
