# Security

## Reporting a vulnerability

Report it privately through GitHub: the repository's **Security** tab, **Report a vulnerability**
(https://github.com/kamilkrzywanski/barleader/security/advisories/new). Please do not open a public
issue for it. A report gets an answer within two weeks; a confirmed issue is fixed in a release,
and the advisory is published with it and credits the reporter unless they would rather not be
named.

Fixes go into the latest release only. While Barleader is at 0.x, the line before it gets no
backports: update to the latest version.

## Security model

Barleader reads barcodes from pixels and draws barcodes from text. It is meant to be safe to call
on images an attacker controls and on text that is secret, such as the `otpauth://` URI of a
one-time password, whose QR code gives the key to anyone who reads it.

### What the library does not do

- **No native code.** It is Java only: no JNI, no `System.load`, no bundled binaries.
- **No dependencies at run time.** The published POM lists nothing outside the test scope, so an
  application that adds Barleader adds no other library.
- **No network, files, processes or environment.** The library opens no socket and no file,
  starts no process, and reads no system property or environment variable. The image and the text
  come only from the caller, and the result goes only back to the caller. The command line
  (`io.github.kamilkrzywanski.barleader.cli`) is the one part that reads the image files and
  writes the output files named on its command line.
- **No logging and no printing.** The library writes nothing to a log, to standard output or to
  standard error.
- **No reflection, serialization or dynamic code.** It loads no class by name and deserializes
  nothing.
- **No randomness.** Encoding is deterministic: the same text and options give the same symbol.

### What it keeps and where text can show up

- **No state between calls.** There is no cache of images, texts or results. The only static
  state is constant tables and, for `BarcodeReader.parallel()`, a pool of at most three daemon
  threads named `barleader`. They hold an image while a read of it runs; a piece of the read
  already running when the read returns, at its time budget for example, runs to its end and
  then lets go of it. `new BarcodeReader()` reads on the calling thread and uses no other thread.
- **Copies in memory.** A read copies the caller's pixels into buffers of its own and makes
  variants of them; the decoded text is a Java `String`, and `BarcodeHit.bytes()` returns a new
  copy of the content bytes on every call. None of them is wiped: they stay in memory until the
  garbage collector reclaims them, as in any JVM library. An application that has to clear
  secrets from memory has to treat the returned hits, and its own pixel arrays, that way.
  `QrCode` keeps only the modules of the symbol, not the text it was made from; `Barcode` keeps
  the text, which `text()` returns.
- **`toString()` holds no content.** `BarcodeHit.toString()` and `Barcode.toString()` give the
  length of the text, not the text, so logging a hit or a barcode does not log what it holds
  (before 0.3.3 they gave the text). `QrCode.toString()` never held it.
- **Exception messages.** The encoders of QR Code, Data Matrix, Aztec and PDF417 name at most the
  one character they cannot hold, or its position, never the text (before 0.3.3 three messages
  that should not occur held the whole text). The linear encoders name the character they refuse,
  and the numeric ones, such as EAN-13 or a wrong check digit, repeat the digits they were given.
- **Output formats.** `QrCode.toSvg()` and the images hold only the modules. `Barcode.toPdf()`
  puts the symbology and the text in the PDF's title, as the human-readable label of the
  document: do not use it for a secret.

### Untrusted images

- Every public read method checks its arguments: a luminance array with its offset, row stride,
  width and height that do not fit the array is refused with `IllegalArgumentException` before
  anything is read.
- A damaged, partial or crafted image gives an empty list or fewer hits. Any exception from a
  read other than for its arguments, a hang, or memory far beyond a few copies of the image is a
  bug, and one that an image can trigger is a vulnerability: please report it. One was found and
  fixed in 0.3.3 (see the self-audit below), so an application that reads images from untrusted
  sources on an earlier version should catch `RuntimeException` around a read.
- The cost of a read grows with the image and with the mode. `timeBudgetMillis` (2.5 s in quick
  and fast mode, 8 s in aggressive mode by default) and `maxAttempts` bound it; one decoder call
  is not interrupted, so a read can end somewhat after its budget. An application that reads
  images from untrusted sources should limit their size, and read only the symbologies it needs:
  `ReadOptions.symbologies(Symbology.QR_CODE)` leaves every other decoder out.
- A barcode's error detection is what stands between damaged bars and a wrong text. For QR Code,
  Data Matrix, Aztec and PDF417 that is Reed-Solomon error correction, and a wrong text needs
  many coordinated errors. A linear code has at most a check digit, and a wrong text from a
  damaged photo is possible: an application that acts on a linear code should validate it.
- Barleader returns the text it reads and nothing more: whether an `otpauth://` URI or any other
  content is genuine and safe to act on is the application's decision.

### The command line

`java -jar barleader.jar` prints the text of each symbol with the control characters escaped,
C0, DEL and C1, as `\xNN` in the tab-separated output and `\uNNNN` in JSON, and the file name the
same way, so a symbol cannot send an escape sequence to the terminal (before 0.3.3 C1 went
through). It decodes the image files with the JDK's ImageIO, which sets no limit on the size an
image file declares: read untrusted files with a memory limit on the JVM.

### On Android

The jar carries R8 and ProGuard rules in `META-INF/proguard/barleader.pro`. They only leave out
the warnings about `java.awt` and `javax.imageio`, which Android does not have; they keep no class
and change no visibility.

## Releases and the supply chain

- Releases are built by the `release` workflow in GitHub Actions from a version tag, and the
  build runs the unit tests before anything is uploaded. Sources and javadoc are published with
  the jar, and every file is signed with the project's GPG key,
  `A980 737C 449D 9107 CCC1  0D6E CFCB 25F1 E098 436B`.
- The upload stops at the Central Portal as a deployment that a maintainer reviews and publishes
  by hand; nothing reaches Maven Central without that step.
- The command line jar attached to each GitHub release is built in the same run from the same
  sources: its classes are the library's, byte for byte, without `module-info.class`.
- On the module path the jar is the module `io.github.kamilkrzywanski.barleader`, which exports
  only the package of the public API.
- The Central token and the GPG key are secrets of the `release` environment, which only a `v*`
  tag can deploy to: a workflow run from a branch or a pull request cannot read them. The release
  job alone may write to the repository, to create the GitHub release; every other job reads.
- A ruleset keeps the `v*` tags from being moved or deleted, by anyone: a released version always
  names the commit it was built from.
- The workflows pin every action to a commit SHA, with its version beside it, and Dependabot
  proposes the updates. Dependabot alerts and security updates, secret scanning and push
  protection are turned on.

## Self-audit, 2026-12-01 (0.3.1)

What was checked, on the sources of 0.3.1:

- **Code review** of the main sources for network, file, process, reflection, serialization,
  logging, environment and native access (none outside the command line); static and shared
  state; what reaches `toString()`, exception messages and the output formats; the argument
  checks of the public read methods; and the lines of the decoders that fuzzing left unvisited.
- **Fuzzing of the decoders** behind error correction, with random input and with input built
  token by token the way each format is: the bit streams of QR Code, rMQR, Micro QR, Data Matrix
  and Aztec, the codewords of PDF417 with their error correction, MaxiCode, DataBar and DataBar
  Expanded, the linear decoders, the four-state postal readers and the character set decoder.
  More than 25 million calls; JaCoCo counted 93% of the lines of the QR Code decoder, 94% of
  Micro QR, 96% of Aztec, 87% of Data Matrix, 93% of PDF417, 90% of MaxiCode and 94% of the
  character set decoder.
- **Fuzzing of the whole reader** through the public API: 86,633 reads of symbols of every type
  the writer makes and of `otpauth://` QR codes, drawn turned, sheared, in perspective, blurred,
  noisy, inverted, partly covered and with modules flipped, and of frames of noise, stripes and
  tiled finder patterns from 1×1 to 900×900 pixels, in every mode, with and without `findAll`,
  from byte arrays and from ten `BufferedImage` types. No exception, no hang, no QR Code, Data
  Matrix, Aztec or PDF417 read as a text other than the one it holds, and no read 3 s past its
  budget; the slowest took 8.6 s in aggressive mode, whose budget is 8 s.
- **Large frames**: a 12-megapixel frame of noise or of tiled finder patterns takes 2.5 s in fast
  mode and 8.1 s in aggressive mode, their budgets, and reads in a 64 MB heap in fast mode and a
  128 MB heap in aggressive mode.
- **The published artifacts**: the jar of 0.3.1 on Maven Central has a good signature from the
  key above, its POM lists test dependencies only, its module exports the API package only, and
  the command line jar of the GitHub release holds the same class files.

Found and fixed in 0.3.3:

- **An Aztec symbol could make a read throw.** A structured append header with an ECI between
  its two letters made `BarcodeReader.read` throw `IndexOutOfBoundsException` in every mode that
  reads Aztec, the defaults included: an image could stop an application that does not catch
  it. Found by reviewing the lines fuzzing had not reached, confirmed with such a symbol drawn
  and read through the public API, and found again by the token-level fuzzer, which reached it
  228 times in a minute on 0.3.1 and never on the fix.
- **The command line passed C1 control characters to the terminal**, U+009B among them.
- **`toString()` and four exception messages held the text**, as described above.

Not covered as closely: the readers that cut rows into bars for DataBar, Telepen, EAN/UPC and
the four-state codes, and the locator of MicroPDF417, of which fuzzing reached 60 to 80% of the
lines. There is no external audit. Most of Barleader's decoders and encoders are ports of
zxing-cpp and ZXing, so a security fix in either is checked against the code Barleader carries.
