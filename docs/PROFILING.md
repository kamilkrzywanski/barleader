# Profiling reads

Use a full JDK 17 or newer with Flight Recorder and thread allocation counters. Run from the repository root with the datasets submodule checked out.

```sh
mvn -q test-compile
java -Xmx768m -cp target/classes scripts/ProfileReads.java fast datasets/artelab-medium-barcode-1d > target/fast.tsv
java -Xmx768m -cp target/classes scripts/ProfileReads.java aggr datasets/artelab-medium-barcode-1d --stride 5 --jfr target/aggr.jfr > target/aggr.tsv
```

The profiler accepts `quick`, `fast`, `aggr`, `fast-all` and `aggr-all`. The last two set `findAll`. Give it one image or a directory. It sorts paths recursively, takes every Nth image starting with the first (`--stride N`), and runs the selection once or `--repeat N` times. Supply an ImageIO plugin on the class path for formats the JDK cannot open, such as WebP. An unreadable image stops the run.

## Per image

After ten warm-up reads, each TSV row records the pass, image, elapsed nanoseconds, CPU nanoseconds and bytes allocated on the calling thread, hit count and attempt names in result order. The reader runs sequentially with the normal attempt limit and no time limit. The counters cover `BarcodeReader.read(BufferedImage, ReadOptions)`, including conversion to gray. Loading the file and printing results happen outside the counters. The summary on stderr gives elapsed time percentiles and mean CPU time and allocation. A miss means an empty result. Evaluate correctness separately with [Snapshot](../README.md#measuring).

For comparisons, use the same JVM, heap, images and options for both builds, repeat in reverse order on an idle machine and leave JFR off. Compare rows by pass and relative path. A reduction in allocated bytes can reduce garbage collection even when a read needs the same minimum heap. To measure that limit on large frames, use the four scenarios in `PeakHeap`, for example

```sh
mvn -q -Ppeak-heap test-compile exec:java -Dexec.args="--least FAST_ALL_SEQUENTIAL_PRINT"
```

## Learning when to try a quarter turn first

After test compilation, run the following in a fresh JVM with thread CPU timing enabled.

```sh
java -cp target/classes:target/test-classes \
  scripts/StudyRotation.java ~/.cache/barleader/datasets/zxing-blackbox
```

This offline experiment times fast single reads and a second, independent
EAN-13/UPC-A probe at 90 degrees on the same luminance. Each labelled PNG is
also tested turned. Folders ending in -2 and -4 are evaluated separately,
so both orientations stay together. The split was chosen after exploring
the corpus and is not an independent estimate for new collections.

A one-split tree chooses the least expensive threshold for the ratio of
vertical to horizontal differences. Training disallows changed first texts
unless they match the label. Infinity keeps the original reader. Cost is
a sum of measured CPU times including the gradient pass, rotation and a
full normal read on misses. It excludes loading, does not simulate deadlines
or shared caches, and measures a possible policy without enabling it.
Review every changed text, especially where a photo contains several codes.

## By stage

Give `--jfr` a new file name. The profiler keeps the recording and prints a table on stderr. Each stack containing the reader call counts once, under the innermost recognised stage or `other`. The CPU column is a share of execution samples taken every 5 ms. The allocation column is a share of the weights of sampled allocations. These estimates can vary on short runs, and truncated stacks may omit the reader. A missing stage may simply have received no samples. Inspect the recording in JDK Mission Control for individual methods. Keep the stage names in `ProfileReads.stage` in sync when renaming reader methods.

The profiler is a standalone script. The library collects no samples or counters.
