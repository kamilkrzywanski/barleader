// SPDX-License-Identifier: Apache-2.0
// Repeats the reads of Corpus.java, in Node.js (node tests/parity.mjs) and in browsers (browser.mjs).

// Browsers know characters of the East Asian sets that Java returns as U+FFFD, so there the
// text may say more. The JavaScript build computes Java's float in double precision, which can
// move the corners. Only the new replay cases allow sub-nanopixel rounding in WebAssembly.
export async function parity(read, load, { exact = true, share = 0, shares = 1 } = {}) {
  const cases = JSON.parse(new TextDecoder().decode(await load('cases.json')));
  const failures = [];
  let hits = 0, count = 0, ms = 0;
  for (let i = 0; i < cases.length; i++) {
    // Always check the small set with known answers, even on a sampled fallback run.
    const replay = cases[i].name.startsWith('replay/');
    if (i % shares !== share && !replay) continue;
    const { name, colour, width, height, mode, findAll, formats, hits: expected } = cases[i];
    const bytes = new Uint8Array(await load(`${i}.bin`));
    const start = performance.now();
    const found = await read({ [colour ? 'data' : 'pixels']: bytes, width, height },
      { mode, findAll, formats: formats ?? undefined, timeoutMs: 2147483647 });
    ms += performance.now() - start;
    count++;
    hits += found.length;
    const actual = JSON.stringify(found.map((hit, n) => comparable(hit, exact, expected[n]?.text,
      replay ? expected[n]?.corners : undefined)));
    const wanted = JSON.stringify(expected.map(hit => comparable(hit, exact)));
    if (actual !== wanted)
      failures.push({ name, colour, mode, findAll, wanted: wanted.slice(0, 400), actual: actual.slice(0, 400) });
  }
  return { count, hits, seconds: Math.round(ms / 100) / 10, failures };
}

function comparable({ format, text, raw, orientation, confidence, corners }, exact, java = '', reference) {
  const javaText = [...java];
  const known = [...text].map((c, i) => (javaText[i] === '\uFFFD' ? '\uFFFD' : c)).join('');
  if (!exact) return [format, known, [...raw]];
  // A rotated UPC with a margin differs by 3e-14 px between JVM and WASM.
  // Keep the original corpus exact and preserve the number and order of all coordinates.
  if (reference) {
    corners = corners.map((point, i) => point.map((value, j) => {
      const expected = reference[i]?.[j];
      return Number.isFinite(value) && Math.abs(value - expected) < 1e-9 ? expected : value;
    }));
  }
  return [format, known, [...raw], orientation, confidence, corners];
}

if (typeof process === 'object' && process.argv[1]?.endsWith('parity.mjs')) {
  const { readFile } = await import('node:fs/promises');
  const { createReader, supportsWasm } = await import('../core.js');
  const corpus = new URL('../target/corpus/', import.meta.url);
  const engine = process.argv[2] ?? (supportsWasm() ? 'wasm' : 'js');
  const wasm = () => readFile(new URL('../dist/barleader.wasm', import.meta.url));
  if (engine === 'wasm' && !supportsWasm()) throw new Error('This Node.js cannot run the module');
  let used;
  const read = createReader(engine === 'js' ? null : wasm, build => { used = build; });
  const result = await parity(read, name => readFile(new URL(name, corpus)), { exact: engine === 'wasm' });
  console.log(used, JSON.stringify(result, null, 1));
  if (result.failures.length || !result.hits || used !== engine) process.exit(1);
}
