// SPDX-License-Identifier: Apache-2.0
'use strict';
const { parentPort } = require('node:worker_threads');
const runtime = require('./runtime');
const rid = runtime(process.platform, process.arch);
const addon = require('./runtimes/' + rid + '/native/barleader.node');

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
