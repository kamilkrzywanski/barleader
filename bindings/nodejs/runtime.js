// SPDX-License-Identifier: Apache-2.0
'use strict';

// npm's libc filter would also reject the macOS and Windows binaries.
module.exports = function runtime(platform, arch, report = process.report) {
  if (platform === 'win32' && arch === 'arm64')
    throw new Error('Barleader requires x64 Node.js on Windows. Windows ARM64 Node.js is unsupported.');
  const os = { linux: 'linux', win32: 'win', darwin: 'osx' }[platform];
  if (!os || !['x64', 'arm64'].includes(arch))
    throw new Error(`Unsupported Barleader platform: ${platform}-${arch}`);
  if (platform === 'linux') {
    const version = report.getReport().header.glibcVersionRuntime;
    const [major, minor] = (version || '0.0').split('.').map(Number);
    if (major < 2 || (major === 2 && minor < 34))
      throw new Error('Barleader requires glibc 2.34+ on Linux. Alpine Linux (musl) is unsupported.');
  }
  return os + '-' + arch;
};
