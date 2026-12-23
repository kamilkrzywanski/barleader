// SPDX-License-Identifier: Apache-2.0
import assert from 'node:assert/strict';
import runtime from 'barleader/runtime.js';

const report = glibcVersionRuntime => ({ getReport: () => ({ header: { glibcVersionRuntime } }) });
assert.throws(() => runtime('linux', 'x64', report()), /musl/);
assert.throws(() => runtime('linux', 'arm64', report('2.33')), /glibc 2.34/);
assert.equal(runtime('linux', 'arm64', report('2.34')), 'linux-arm64');
assert.equal(runtime('linux', 'x64', report('2.40')), 'linux-x64');
assert.throws(() => runtime('win32', 'arm64'), /x64 Node.js/);
assert.equal(runtime('win32', 'x64'), 'win-x64');
assert.equal(runtime('darwin', 'arm64'), 'osx-arm64');
assert.equal(runtime('darwin', 'x64'), 'osx-x64');
