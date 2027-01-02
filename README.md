# Barleader

A pure-Java barcode reader that reads what others miss, and writes every common symbology too: every one of the ZXing and Barcode-Lib4J writers. No JNI, no OpenCV and no native libraries. Apache License 2.0.

**[Try it in your browser](https://kamilkrzywanski.github.io/barleader/)** · Choose a sample or scan your own image. Photos stay on your device.

![Four photos that ZXing reads nothing from and Barleader reads with its default options: an EAN-13 label photographed without autofocus, a tilted Aztec symbol, a Data Matrix on textured metal and a Micro QR on a bottle cap](docs/images/comparison.jpg)

<sub>Read with the default `new BarcodeReader().read(image)`, against the usual ZXing 3.5.4 call described under [Accuracy](#accuracy). Photos from the [Arte-Lab Medium Barcode 1D](https://doi.org/10.5220/0002811600050011) set (CC BY 3.0) and the [zxing-cpp](https://github.com/zxing-cpp/zxing-cpp) test samples (Apache 2.0).</sub>

Barleader reads QR Code, Micro QR, Data Matrix, Aztec, PDF417, Code 128, Code 39, Code 93, EAN-13, EAN-8, UPC-A, UPC-E, ITF, Codabar and the GS1 DataBar family from photos and scans. The detectors and bit decoders are a Java port of the read path of [zxing-cpp](https://github.com/zxing-cpp/zxing-cpp) 3.1.1, and the binarizers and Reed-Solomon decoders a port of [ZXing](https://github.com/zxing/zxing) 3.5.4. Around them sits a ladder of image variants (inversion, contrast, illumination, thresholds, rotations, scales, a finder for tilted linear symbols) that is tried until one of them decodes. On hard images it reads far more than the usual Java ZXing call, and on clean images it stops after the first attempt.

**Status: young.** The API is small and may still change before 1.0. [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) describes the attempt ladder, the packages and how the measurements are made.

## Getting started

The [Node.js package](bindings/nodejs/README.md) includes TypeScript declarations and an example using sharp.

The optional [native C SDK](native/USAGE.md) and [Python package](bindings/python/README.md) read and generate barcodes without a JVM. The macOS binaries require macOS 15 or later. Install with `python -m pip install "barleader[images]==0.6.2"`. See the [build instructions](bindings/python/RELEASE.md).

See the [.NET 8+ package](bindings/dotnet/README.md) for C# examples, including file input with ImageSharp.

The [browser package](bindings/wasm/README.md) is the same reader in WebAssembly: `npm install barleader-wasm`.

```xml
<dependency>
    <groupId>io.github.kamilkrzywanski</groupId>
    <artifactId>barleader</artifactId>
    <version>0.6.2</version>
</dependency>
```

```java
BarcodeReader reader = new BarcodeReader();

for (BarcodeHit hit : reader.read(ImageIO.read(new File("label.jpg")))) {
    System.out.println(hit.symbology() + " " + hit.text());
}
```

`read` never throws for an image without a barcode. It returns an empty list. One `BarcodeReader` can be shared by any number of threads.

Java 17 or later, and nothing else at run time. On the module path the module is `io.github.kamilkrzywanski.barleader`. Only the package `io.github.kamilkrzywanski.barleader` is exported; everything else is internal.

On Android: Android 7.0 (API 24) and later, and Android 4.2 (API 17) to 6.0 (API 23) with core library desugaring. An app reads luminance arrays, such as the Y plane of a camera frame, with `read(byte[] luminance, int width, int height, ReadOptions)`, and draws what it writes from `Barcode.isDark(x, y)`; the `BufferedImage` overloads, `toImage`, `toSvg` and `toPdf` need `java.awt`, which Android does not have. [docs/ANDROID.md](docs/ANDROID.md) says how this is checked and which Java APIs the library leaves alone because Android lacks them.

## Options

```java
ReadOptions options = ReadOptions.aggressive()          // the full ladder, up to 8 s and 100 attempts
        .findAll(true)                                  // every symbol, not only the first
        .symbologies(Symbology.QR_CODE, Symbology.EAN_13);

List<BarcodeHit> hits = reader.read(image, options);
```

| | `ReadOptions.fast()` (default) | `ReadOptions.aggressive()` |
| --- | --- | --- |
| Ladder | original image; then single lines across the boxes of linear symbols found at any angle by voting parallel edge segments, each cut into bars between its own peaks and valleys, where they read nothing rows of those boxes read for EAN-13 and UPC-A with more rows where the first show the guards of a symbol, the patches of parallel bars at the angle of their own gradients and the crops of those boxes, also thresholded for EAN-13, UPC-A, Code 128 and Code 39 and read again padded, turned, lengthened and located again inside large crops; then, when those read nothing, or with `findAll` while a symbol the locators found stays unread, PDF417 from its start pattern and row indicators, inversion, contrast stretch, illumination, 90/180/270°, mean and Otsu thresholds, 2× scale, 2× and 4× box downscale of large photos, the thresholds, illumination, contrast stretch, the padded, halved and quartered frame turned by 90° for vertical linear symbols, and QR/Micro QR/Aztec/Data Matrix finders, a QR Code also from two of its three finder patterns; after a miss, or with `findAll` while something located stays unread, QR and Aztec Codes fitted to the gray image, bent and with their blur taken out, EAN-13 and UPC-A on deblurred copies of those crops, fits of Code 128 and Code 39 with modules of about a pixel to the gray profile of every patch of bars and of EAN-13 and UPC-A to that of the two strongest, and last EAN-13 and UPC-A joined from halves read on different rows, the fits and the halves only on a photo where the edge segments found a crop, and after a miss of all that Data Matrix fitted to the gray image as well; with `findAll`, last, the patches left that look like a matrix symbol | every step of the fast ladder, then, where those read nothing only for what the image shows a sign of, and with `findAll` after a read only where something located is left unread, ±15° and ±30°, a finer search for tilted linear symbols, a pyramid, tiles, Sauvola, Gaussian threshold, scales, morphology and quadrilateral candidates |
| Budget | 2.5 s, 40 attempts | 8 s, 100 attempts besides those the last steps of the fast ladder take |

A clean symbol is read on the first attempt in either mode, so `aggressive()` only costs more on images that need it.

`ReadOptions.quick()` stops the fast ladder early: it reads the image as it is and the linear symbols the locators found, from lines and rows of the frame and from their crops, and nothing after that. It is for a stream of images most of which hold no barcode, or where a symbol is expected sharp. On KAIST's 788 photos without a barcode it takes a third of the CPU time of fast mode, measured side by side (0.12 s a photo against 0.38 s on efficiency cores), on the Arte-Lab photos 68% and on KAIST's test photos 82%. It reads something on 5.4% fewer of the 16,382 snapshot images than fast mode: 341 of the Arte-Lab labels where fast reads 395, 1,776 of KAIST's 2,000 test photos where fast reads 1,846, 384 of BoofCV's QR codes where fast finds 510 and 3,837 BarBeR codes where fast reads 4,074. On 91 images it returns another text than fast mode, on all but three a matrix symbol or PDF417 where fast mode returns the EAN or UPC beside it. What it misses are matrix codes the image as it is does not show clearly, and linear symbols too blurred or too small for the lines, rows and crops; ZXing reads 205, 1,224, 149 and 2,484 of the same sets.

- **Symbologies.** `Symbology.defaults()` is QR Code, Micro QR, Data Matrix, Aztec, PDF417, Code 128, Code 39, EAN-13, EAN-8, UPC-A and UPC-E. Code 93, ITF, Codabar, DataBar, DataBar Limited and DataBar Expanded are read when you ask for them. The DataBar readers scan every row of every attempt: on 980 images without DataBar they added no false read and about a sixth more CPU in fast mode. Fewer symbologies make a read faster: without any 2D symbology the matrix detectors do not run at all. MaxiCode, Telepen, DX film edge, rMQR, MicroPDF417 and the Royal Mail and Japan Post postal codes are experimental and lightly tested, and read only when you ask for them: Telepen, DX film edge and pure MaxiCode hits carry the corners of the whole image. In aggressive mode, MaxiCode can also be located by its central rings and returned with estimated corners.
- **One symbol or all.** Without `findAll` a read returns one symbol, the first the ladder finds, and each image of the ladder decodes the 2D symbologies before the linear ones, except that fast and aggressive mode read the EAN and UPC of the original image first. On a package with a QR Code or Data Matrix beside its EAN-13, they therefore return the EAN-13 when the original image reads, and quick mode the 2D symbol; when it does not, the crops of linear symbols are read before the variants of the whole frame, and the EAN-13 can come back instead. To get the product code, ask only for the retail symbologies, `symbologies(Symbology.EAN_13, Symbology.EAN_8, Symbology.UPC_A, Symbology.UPC_E)`, or read with `findAll(true)` and pick from the list. With `findAll` a read stops after any step once every box and strip of bars the locators found, and every QR finder ring and Aztec bullseye that a square fits and PDF417 start or stop pattern, lies under a read that the frame confirms; a box far weaker than the strongest, or flat like a line of text, does not count. A Data Matrix shows the locators no sign, so it is looked for once more before such a stop, and then the patches of the frame that look like a matrix symbol are read by themselves. A symbol the locators do not see can still stay unread where a later variant of the whole frame would have read it. Beside 0.3.3, which ran every variant, fast mode with `findAll` reads 9,433 of 10,260 labelled codes on our sets where it read 9,221, and loses none on the Tapirscan benchmark; aggressive mode reads 9,454 where it read 9,283, and one code fewer on the Tapirscan benchmark. `attempt()`, the corners and the orientation of a hit say which step read it, and as the candidates come first with `findAll` too, they differ from 0.3.3 on about one image in six, nearly always for the same texts.
- **EAN/UPC supplements.** `eanAddOn(EanAddOn.READ)` also reads the 2- or 5-digit add-on printed to the right of an EAN or UPC symbol, such as a book price; `EanAddOn.REQUIRE` returns such a symbol only together with its add-on. The default, as in zxing-cpp, is `IGNORE`.
- **Budgets.** `maxAttempts(int)` and `timeBudgetMillis(long)`. The time budget makes the result depend on how fast and how busy the machine is. `timeBudgetMillis(Long.MAX_VALUE)` leaves only the attempt budget, and the same image then gives the same hits on every machine. The last steps, the Code 128 and EAN fits, decode no image variant and run after the attempts are used up; only the time budget stops them.
- **Threads.** `new BarcodeReader()` does everything on the calling thread and stops at the first hit. It uses the least CPU, which suits a server that reads one image per request or an application that reads many images at once. `BarcodeReader.parallel()` runs the independent variants of one read side by side on a pool of at most three daemon threads shared by every such reader, and returns a single image sooner for somewhat more CPU. `new BarcodeReader(executor)` runs them on your executor instead; a read called from one of its threads cannot deadlock, because the calling thread also runs every variant the executor has not started. All three return the same hits; `BarcodeReader.sequential()` is the same as `new BarcodeReader()`.

## Input

- `read(BufferedImage)`: any image ImageIO or Java 2D produces. Common rasters (`INT_RGB`, `INT_ARGB`, `3BYTE_BGR`, `4BYTE_ABGR`, `BYTE_GRAY`) are read straight from the array behind them; anything else goes through `getRGB`. Taking that array marks the image's `DataBuffer` untrackable, as `DataBufferByte.getData()` says: Java 2D no longer caches that image in video memory, so an application that draws the image on screen after reading it may want to read a copy.
- `read(byte[] luminance, int width, int height, ReadOptions)` and the variant with `offset` and `rowStride`: 8-bit luminance, 0 black to 255 white, such as the Y plane of a camera frame. The array is copied.

## What you get

`BarcodeHit` is a record:

| Field | Meaning |
| --- | --- |
| `text` | The decoded text. Byte content without an ECI is UTF-8 when it is valid UTF-8; QR Code and Micro QR can also be Shift_JIS, as in zxing-cpp; otherwise ISO-8859-1. GS1 symbols return the element string without parentheses. UPC-A has 12 digits and UPC-E 8. |
| `symbology` | One of `Symbology`. |
| `corners` | The symbol outline in source-image pixels, also after rotation and scaling. Linear symbols give the two ends of the scan line; stacked DataBar gives the four corners of its rows. |
| `orientationDegrees` | Clockwise degrees with the Y axis down, or `-1` when unknown. |
| `bytes` | The content as the symbol stores it, before any character set is applied: for QR Code, Micro QR, Data Matrix, Aztec and PDF417 the data bytes without ECI designators, so binary payloads come back intact; for the other symbologies the characters of the text. |
| `addOn` | The EAN/UPC supplement when `eanAddOn` asked for it and one was read, else empty. |
| `details` | What the symbol says about its content, as `SymbolDetails`: the symbology identifier of ISO/IEC 15424 that a hand scanner sends in front of the text (`]C1` for GS1-128, `]Q3` for a GS1 QR Code; `gs1()` tells them all), the ECIs it announces, its place in a message split over several symbols (`sequence()` with index, size and id: structured append, Macro PDF417), and whether it is meant to set up the reader. |
| `confidence` | A heuristic in `[0, 1]` from the order of the attempt that read the symbol. It is not a calibrated probability. |
| `attempt` | The name of that attempt, such as `original-hybrid` or `rotate--15.0`. For diagnostics only; names may change between versions. |

## Accuracy

**These are results on working sets, not on unseen images.** The sets below were used while developing Barleader, so expect lower numbers on new photos, and do not read the tables as a neutral ranking of libraries. [docs/BENCHMARKS.md](docs/BENCHMARKS.md) has the rules for tuning and for publishing numbers.

All numbers come from this repository and its `datasets` submodule, [barleader-datasets](https://github.com/kamilkrzywanski/barleader-datasets) (`git submodule update --init datasets`), and can be repeated with the commands in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md). "ZXing" is the call most Java code makes: `MultiFormatReader` with `HybridBinarizer`, `BufferedImageLuminanceSource` and `TRY_HARDER`.

**zxing-cpp 3.1.1 sample images.** The 464 labelled images of the zxing-cpp test suite that ImageIO can open and whose symbology both libraries read by default:

| Symbology | Images | ZXing | fast | aggressive |
| --- | ---: | ---: | ---: | ---: |
| QR Code | 118 | 87 | 116 | 116 |
| Micro QR | 15 | 0 | 15 | 15 |
| Data Matrix | 79 | 41 | 79 | 79 |
| Aztec | 47 | 20 | 47 | 47 |
| PDF417 | 56 | 52 | 56 | 56 |
| Code 128 | 22 | 21 | 22 | 22 |
| Code 39 | 14 | 10 | 13 | 13 |
| EAN-13 | 37 | 34 | 37 | 37 |
| EAN-8 | 9 | 8 | 8 | 8 |
| UPC-A | 47 | 44 | 47 | 47 |
| UPC-E | 20 | 20 | 20 | 20 |
| **Total** | **464** | **337** | **460** | **460** |

When they are asked for, the opt-in symbologies read all of their samples: 245 of 245 DataBar, DataBar Limited and DataBar Expanded images, 18 of 18 ITF, 15 of 15 Codabar (14 in fast) and 3 of 3 Code 93. The experimental ones read 8 of 8 MaxiCode, 4 of 4 Telepen, 3 of 3 rMQR, 7 of 7 MicroPDF417 and 2 of 3 DX film edge, where the third gives frame `20A` and zxing-cpp's test expects `21`; on 15,599 photos and samples without them, rMQR and MicroPDF417 read nothing in either mode. On BarBeR's ZVZ part the postal readers read 192 of its 199 labelled Royal Mail codes and 13 of 17 Japan Post codes, and nothing on 16,400 images without them. With `eanAddOn(EanAddOn.READ)` all 10 EAN-13 and UPC-A samples that carry a supplement come back with it. Across all 795 images, including the three of zxing-cpp's false-positive set, one text is wrong: an Italian Code 32 pharmacode returned as its raw Code 39 text.

**Arte-Lab Medium Barcode 1D.** 430 phone photos of EAN-13 labels, half of them taken without autofocus ([Zamberletti et al., VISAPP 2010](https://doi.org/10.5220/0002811600050011), CC BY 3.0):

| | ZXing | fast | aggressive |
| --- | ---: | ---: | ---: |
| Labels read | 205 | 396 | 404 |
| Wrong texts | 9 | 1 | 1 |

The aggressive ladder was tuned on these photos, so treat 404 as what the ladder can reach on this kind of image, not as a measurement on unseen data.

**Public sets outside the repository.** `scripts/fetch-datasets.sh` and the snapshot run in [Measuring](#measuring) give these numbers, all with the default symbologies and no time budget. ZXing, fast and aggressive return one symbol an image; only `findAll` looks for the rest, which is what counts on images with many codes.

| Set | Labelled | ZXing | fast | aggressive | fast, `findAll` |
| --- | ---: | ---: | ---: | ---: | ---: |
| KAIST DEAL test split, EAN-13 photos (wrong texts) | 2000 | 1224 (73) | 1849 (10) | 1857 (10) | 1845 (6) |
| KAIST DEAL EAN-8 photos | 90 | 70 | 89 | 90 | 89 |
| BoofCV QR v3, QR codes found by place | 1232 | 149 | 510 | 510 | 1188 |
| BarBeR without its Arte-Lab and KAIST parts, codes read | 5176 | 2484 | 4076 | 4088 | 4626 |

On KAIST's 788 photos without a barcode, ZXing reads something on 7, and fast and aggressive on none. On BarBeR's ParcelBar part, Code 128 on parcels with modules of one to two and a half pixels, fast reads 699 of the 1,142 codes and aggressive 704, where ZXing reads 228; under about 1.3 pixels a module a threshold hardly reads any code, and what fast mode reads there comes from the fit of the gray profile. BarBeR counts codes ZXing knows but Barleader reads only when asked, such as the Interleaved 2 of 5 of its SKUU DSP Lab part. Its annotation tool saved the texts HTML-escaped (`&amp;` for `&` in 154 URLs and XML payloads), broke some lines where the symbol has none, and wrote binary payloads with NUL as `^`, as the hex of their characters in ISO-8859-1 (Aztec, Data Matrix) or in code page 437 (PDF417), or as code page 437 text; the scorer undoes all of it. A real Data Matrix, QR Code or PDF417 that a set leaves unlabelled, or labels as unreadable, counts as a wrong text, and without `findAll` it can take the place of the labelled code on the same photo: that is the one code fewer on BarBeR since large and bent Data Matrix symbols are read. Without `findAll` the linear symbols the locators find are read before the variants of the whole frame, so on a package the EAN-13 now comes back before a QR Code beside it: two KAIST photos that returned the QR Code read their labelled EAN-13, and one BoofCV photo returns the UPC-A beside its QR Code.

**Speed.** A clean symbol is read on the first attempt in a few milliseconds. On the 430 Arte-Lab photos (1152×864 to 2976×2232 pixels, most of them hard), read one after another on a 12-thread laptop (i7-1365U), the default reader took about 0.12 s a photo in fast mode and 0.2 s in aggressive mode, on one core; `BarcodeReader.parallel()` took about 0.08 s and 0.11 s, for 0.22 s and 0.3 s of CPU spread over four threads. On KAIST's 788 photos without a barcode, where every mode runs to its end, the default reader took 0.15 s in fast mode and about 1 s in aggressive mode, `parallel()` 0.09 s and 0.44 s, for 0.23 s and 1.2 s of CPU. `mvn -q -Pspeed test-compile exec:java -Dexec.args="datasets/artelab-medium-barcode-1d"` measures both again. Numbers depend on the machine and on what else runs on it; the relative cost of the modes does not. With `findAll` a read stops once everything the locators found is read: on 8,337 of our snapshot images, read on the performance cores of a Core Ultra 9 285HX, the median image took 142 ms of CPU in fast mode of 0.4.0 where 0.3.3 took 431, and 172 ms in aggressive mode where it took 1,353. The hard images, on which something located stays unread, kept the mean higher: 337 ms where 0.3.3 took 775, and 606 ms where it took 2,074. A photo without a barcode took 153 ms in fast mode where it took 182, and 0.9 s in aggressive mode as before. 0.5.0, read beside 0.4.0 on all 9,643 images, each image by both back to back on the same efficiency core and in both orders, takes as much CPU time as 0.4.0 in fast mode with `findAll` and 27.5% less in aggressive mode with `findAll`; without `findAll` fast mode takes 7% more and aggressive mode 16% less. On KAIST's 788 photos without a barcode fast mode takes about a fifth more, with `findAll` or without, and aggressive mode 27% less, 31% with `findAll`.

**Robustness.** 1,500 random, degenerate (from 1×1 pixel to 3 megapixels) and damaged images in every mode raise no exception. On frames of 20 megapixels or more the reader looks for the area containing the image before decoding it.

**Large photos.** Without `findAll`, quick and fast mode first try a reduced copy when the area to read is at least 6 megapixels. Aggressive mode also tries the fast ladder on that copy when the attempt budget is at least 100 and the requested formats include EAN, UPC, Code 128, Code 39 or QR Code. A large linear code may then be read before a smaller symbol on the same photo. When the copy yields a QR Code and linear formats are enabled, aggressive mode checks the original first so a small product code can still take priority. Use `findAll(true)` to start at full resolution and look for multiple symbols.

## Writing barcodes

```java
Barcode label = BarcodeWriter.encode(BarcodeType.GS1_128, "(01)09501101530003(17)250630(10)AB-123");
ImageIO.write(label.toImage(2), "png", new File("label.png"));  // 2 pixels a module, bars 60 modules high
Files.writeString(Path.of("label.svg"), label.toSvg());
Files.write(Path.of("label.pdf"), label.toPdf(0.33));             // vector, 0.33 mm a module
label.draw(graphics, 72, 72, 0.33 * 72 / 25.4);                  // on any Graphics2D, here a page in points
ImageIO.write(label.toImage(2, RenderOptions.defaults().barHeight(40).humanReadable(false)), "png", new File("bare.png"));

Barcode book = BarcodeWriter.encode(BarcodeType.ISBN_13, "978-3-16-148410", WriteOptions.defaults().addOn("51299"));
Barcode matrix = BarcodeWriter.encode(BarcodeType.DATA_MATRIX, "Zażółć gęślą jaźń",
        WriteOptions.defaults().dataMatrixShape(DataMatrixShape.RECTANGLE));
Barcode ticket = BarcodeWriter.encode(BarcodeType.PDF_417, text,
        WriteOptions.defaults().pdf417(Pdf417Options.defaults().errorCorrection(4).columns(6)));
Barcode aztec = BarcodeWriter.encode(BarcodeType.AZTEC, text, WriteOptions.defaults().aztec(AztecOptions.defaults().layers(-2)));
```

`BarcodeType` lists what it writes: QR Code and GS1 QR Code, Data Matrix and GS1 Data Matrix (square or rectangular), PDF417 (also truncated), Aztec (compact and full), Code 128 (code sets chosen as the text goes, or all A, B or C), GS1-128, EAN-14, SSCC-18, Code 39 (also extended, with the optional modulo 43 check character), PZN and PZN8, Code 93 (also extended), Codabar, Code 11, ITF, EAN-13, EAN-8, UPC-A and UPC-E with 2- and 5-digit add-ons, ISBN-13 and ISMN. That is every symbology of ZXing's writers and of [Barcode-Lib4J](https://github.com/vws-java/Barcode-Lib4J) 3.2.0. A `Barcode` is its modules, `isDark(x, y)`, `width()` and `height()`, and its quiet zones, which `toImage`, `toSvg` and `toPdf` draw around it; a linear symbol is one row of modules that a drawing stretches to the bar height.

A drawing of a linear symbol has its human-readable line, laid out as Barcode-Lib4J lays it out: centred under the bars, or for EAN and UPC as on a retail label, the digits in groups under the halves of the symbol and the first and last beside it, the guard bars reaching down between the groups, an add-on's digits above its shortened bars, and the ISBN or ISMN above the symbol. `RenderOptions` sets the bar height, the font and its size, or leaves the line out. The line is glyph outlines in the SVG and the PDF too, so they look the same everywhere and the PDF embeds no font; drawing it needs a font from AWT, which a headless JDK without fonts does not have. `toPdf(millimetres)` writes one vector page the size of the drawing, with no library behind it. `draw(graphics, x, y, moduleSize)` puts the same drawing on any `Graphics2D`, such as a page of PDFBox or OpenPDF or a print job: it fills a rectangle a bar and the line as outlines in the current paint, leaves the background and the graphics state alone, and returns the area it covered; `bounds(moduleSize, options)` gives that area beforehand.

GS1 content is element strings with each application identifier in parentheses, checked as Barcode-Lib4J checks them. A value of variable length that is not the last ends with GS (`\u001D`), and `#` as the check digit of AI 00, 01 or 02 has it computed. Text in a 2D symbol that fits ISO-8859-1 is written without an ECI, other text as UTF-8 with ECI 26, and `charset(...)` chooses another. `compact(true)` takes the minimal encoders of Code 128, QR Code and Data Matrix, and lets PDF417 split the text among character sets.

The encoders are ports of ZXing's, and of Barcode-Lib4J's for Code 11, PZN, ISBN, ISMN, EAN-14, SSCC-18, the add-ons, the quiet zones and GS1 Data Matrix outside the minimal encoder. For the same choices every module is the one ZXing or Barcode-Lib4J writes; the tests check that, and that the reader reads the result back. For supplementary Unicode characters such as emoji, which some ZXing writers reject, the tests check the decoded text. Two bugs of ZXing's minimal Data Matrix encoder are fixed here as well: it sizes the 12×36 rectangle as 33 codewords instead of 22 and fails on 17 to 33 codewords in a rectangle, and it ends data in EDIFACT without the unlatch, so that 252 of its 15,000 compact symbols of random texts in the three shapes read back with extra characters. The defaults are the quiet zones of ISO and Barcode-Lib4J (ten modules for the linear codes, EAN and UPC their own, 4 for QR Code, 1 for Data Matrix, 2 for PDF417, none for Aztec), a wide-to-narrow ratio of 2.5, PDF417 error correction level 2 with rows three modules high where ZXing draws four, and 23% Aztec error correction as ISO/IEC 24778 recommends, where ZXing takes 33%.

### QR Code

`QrCode` writes QR Code with every setting of its own:

```java
QrCode qr = QrCode.encode("https://example.com");
ImageIO.write(qr.toImage(8), "png", new File("qr.png"));        // 8 pixels a module, 4-module quiet zone
Files.writeString(Path.of("qr.svg"), qr.toSvg());

QrCode label = QrCode.encode("Zażółć gęślą jaźń", QrOptions.defaults()
        .errorCorrection(QrErrorCorrection.Q)                     // L, M (default), Q or H
        .version(5)                                               // fixed size; default: the smallest that fits
        .mask(-1));                                               // default: the lowest penalty
QrCode binary = QrCode.encode(bytes, QrOptions.defaults());       // byte mode, no ECI
QrCode small = QrCode.encode("ORDER 12345678901234 for café", QrOptions.defaults().compact(true));
```

The text is one segment in the most compact mode that holds all of it: numeric, alphanumeric, byte, or Kanji with `charset(Shift_JIS)`. Text that fits ISO-8859-1, the character set QR Code assumes, is written in it without an ECI; any other text is UTF-8 announced with ECI 26, so a reader does not have to guess. `charset(...)` sets it, announced with its ECI, and `gs1(true)` marks GS1 element strings. `compact(true)` instead splits the text into segments of different modes and character sets for the fewest bits, as ZXing's `QR_COMPACT` does: smaller symbols for mixed text, which every reader then has to decode segment by segment. `isDark(x, y)` and `size()` give the modules for drawing them yourself. The encoder is a port of ZXing's, and for the same choices every module is the one ZXing writes; the tests check that, and that both readers read the result back.

## What it does not read yet

- MaxiCode is opt-in. Quick and fast work best on clean, upright symbols filling the image. Aggressive mode also tries up to three ring centres per scan frame, on frames at least 90 pixels on each side and up to 2 MP. Small rings, severe perspective and uneven lighting can still defeat the detector. It has been tried on very few real photos.
- Telepen and DX film edge are read from the rows of each attempt, but have been tried on a handful of samples only.
- POSTNET, Intelligent Mail, Australia Post and KIX without the Royal Mail start, stop and check.
- QR Model 1, Han Xin, DotCode and Code 32 as an Italian pharmacode (it reads as its Code 39 text).

## Command line

```bash
mvn -DskipTests package
java -jar target/barleader.jar label.jpg
java -jar target/barleader.jar --aggressive --all --formats=QR_CODE,EAN_13 --addon=read --json scans/*.png
java -jar target/barleader.jar qr --level=Q --module=8 --out=qr.png "https://example.com"
java -jar target/barleader.jar qr "Zażółć gęślą jaźń" > qr.svg
java -jar target/barleader.jar write --type=CODE_128 --module=2 --out=code.png "ABC-123"
java -jar target/barleader.jar write --type=PDF_417 --level=4 --truncated --out=ticket.svg "Zażółć gęślą jaźń"
java -jar target/barleader.jar write --type=EAN_13 --add-on=12 --mm=0.33 --out=label.pdf 590123412345
```

Plain output is one tab-separated line per symbol: file, symbology, text, attempt, orientation, corners and the EAN/UPC supplement (`-` when there is none). Tabs and line breaks in the text are escaped. `--json` prints one JSON object per symbol, with the symbology identifier and, where the symbol has them, its ECIs and its place in a split message. The exit code is 0 when every image had a symbol, 1 when one had none, and 2 for wrong usage or an unreadable file.

`qr` writes a QR Code instead: an image in the format of the `--out` extension, or SVG, also on standard output when there is no `--out`. `--level`, `--version`, `--mask`, `--charset`, `--gs1` and `--compact` are the `QrOptions`, `--module` the pixels a module and `--quiet` the quiet zone in modules. `write --type=...` writes any `BarcodeType` the same way, also to a `.pdf`, with the `WriteOptions` and `RenderOptions` as options (`java -jar target/barleader.jar write --help` lists them); `--level` is L, M, Q or H for QR Code, 0 to 8 for PDF417 and a percent for Aztec, and `--mm` the millimetres a module in a PDF.

## Building

```bash
mvn verify
```

This needs JDK 17 or later and Maven 3.9. CI builds on JDK 17, 21 and 25: [.github/workflows/verify.yml](.github/workflows/verify.yml). The default build skips the Arte-Lab photos; `mvn -Partelab test` reads the named frames whose text is pinned.

## Measuring

Everything in this section runs on working sets. Read the [benchmark rules](docs/BENCHMARKS.md) before tuning the reader or quoting a result.

`mvn -q -Psnapshot test-compile exec:java -Dexec.args="target/snapshot.tsv"` reads every image of the sets in the repository and its `datasets` submodule, and 1,040 synthetic frames made in the run that count as a set of their own, with plain ZXing and in each mode, without a time budget, and writes every read plus a scored summary (`target/snapshot.tsv.summary.md`). Two runs of the same code give the same bytes, so a `diff` between runs before and after a change lists exactly the reads it moved. `scripts/fetch-datasets.sh` downloads more public sets that need no account (KAIST DEAL, the ZXing test images, BoofCV QR v3) to `~/.cache/barleader/datasets`, checking their SHA-256, and unpacks BarBeR from `BARBER_ZIP=<archive>` (it needs an account, so it is not downloaded); `--external <that dir>` adds them to the run. `--rescore` before the file name scores an existing run again with the current labels (give it the same `--external`), without reading an image.

The last table of the summary groups the first matching read by `attempt()`. The *only* columns count images where just one of fast and aggressive matched a label. A winning attempt can hide a later one that would also succeed. Use [the read profiler](docs/PROFILING.md) to measure CPU time and allocation by image and sample where they go.

## Packages

| Package | Role |
| --- | --- |
| `io.github.kamilkrzywanski.barleader` | The API: `BarcodeReader`, `ReadOptions`, `BarcodeHit`, `Symbology` for reading; `BarcodeWriter`, `BarcodeType`, `WriteOptions`, `Barcode`, `RenderOptions` and the settings of QR Code, Data Matrix, PDF417 and Aztec for writing. Also the attempt ladder (`Scan`) and the tilted-band finder. |
| `….image` | Luminance, rotations, scales, homographies, and the binarizers. |
| `….ecc` | Reed-Solomon: decoding with errors and erasures as zxing-cpp's librscpp does it, and ZXing's encoder. |
| `….qr` | The QR Code encoder and the version table the reader shares. |
| `….encode` | The other writers: the linear symbologies, GS1 element strings, and the Data Matrix, PDF417 and Aztec encoders. |
| `….preprocess` | Thresholds and morphology: Otsu, local mean, Gaussian, Sauvola, erosion, dilation. |
| `….decode` | Linear readers, the lines read across a located symbol, PDF417, MicroPDF417, MaxiCode, DataBar, the fits of Code 128 and EAN to the gray profile, text decoding. |
| `….retail` | The rows of a located symbol read for EAN-13 and UPC-A: run widths and module darkness cut and read several ways, rows that agree linked where the frame shows the bars unbroken. |
| `….locate` | QR, Micro QR, rMQR, Aztec and Data Matrix detectors and bit decoders. |
| `….cli` | The command line. |

## Principles

- Detection and decoding follow zxing-cpp 3.1.1. Every ported class names its source file, and [NOTICE](NOTICE) lists them.
- Writing follows ZXing's writers module for module, and Barcode-Lib4J's where ZXing has none.
- It runs on Android from API 24, and from API 17 with core library desugaring, so it uses no Java API that Android adds later, such as `VarHandle` or `CharSequence.isEmpty()`; `scripts/android-api-check.sh` checks every push ([docs/ANDROID.md](docs/ANDROID.md)).
- A false read is worse than no read. A linear symbol has to repeat on a parallel strip; a full EAN-13 or UPC-A may instead repeat on any other row, as zxing-cpp requires, except on shrunken images and band crops. Variants that only make sense for matrix codes do not decode linear ones.

## License

Apache License 2.0, see [LICENSE](LICENSE). The ported zxing-cpp, ZXing and Barcode-Lib4J code keeps its authors' copyright, see [NOTICE](NOTICE). The Arte-Lab photos in the `datasets` submodule and the eight of them in `src/test/resources/artelab` are CC BY 3.0, and the zxing-cpp samples Apache 2.0.
