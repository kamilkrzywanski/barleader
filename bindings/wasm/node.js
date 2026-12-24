// SPDX-License-Identifier: Apache-2.0
import { readFile } from 'node:fs/promises';
import { createReader } from './core.js';

export const read = createReader(() => readFile(new URL('./dist/barleader.wasm', import.meta.url)));
