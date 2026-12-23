// SPDX-License-Identifier: Apache-2.0
'use strict';
const { parentPort } = require('node:worker_threads');
const os = { linux: 'linux', win32: 'win', darwin: 'osx' }[process.platform];
const addon = require('./runtimes/' + os + '-' + process.arch + '/native/barleader.node');

parentPort.on('message', job => {
  if (job.op === 'close') {
    parentPort.close();
    return;
  }
  try {
    const result = job.op === 'read' ? addon.read(job) : addon.write(job);
    parentPort.postMessage({ id: job.id, result }, result.pixels ? [result.pixels.buffer] : []);
  } catch (error) {
    parentPort.postMessage({ id: job.id, error: error.message });
  }
});
