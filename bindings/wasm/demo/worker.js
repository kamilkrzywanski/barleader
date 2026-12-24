// SPDX-License-Identifier: Apache-2.0
import { read } from './reader/index.js';

onmessage = async ({ data: { id, file, options } }) => {
  const start = performance.now();
  try {
    const hits = await read(file, options);
    postMessage({ id, hits, ms: performance.now() - start });
  } catch (error) {
    postMessage({ id, error: String(error.message ?? error) });
  }
};
