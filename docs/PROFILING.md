# Profiling reads

Use a full JDK 17 or newer with Flight Recorder and thread allocation counters. Run from the repository root with the datasets submodule checked out.

```sh
mvn -q test-compile
java -Xmx768m -cp target/classes scripts/ProfileReads.java fast datasets/artelab-medium-barcode-1d > target/fast.tsv
java -Xmx768m -cp target/classes scripts/ProfileReads.java aggr datasets/artelab-medium-barcode-1d --stride 5 --jfr target/aggr.jfr > target/aggr.tsv
```

The profiler accepts `quick`, `fast`, `aggr`, `fast-all` and `aggr-all`. The last two set `findAll`. Give it one image or a directory. It sorts paths recursively, takes every Nth image starting with the first (`--stride N`), and runs the selection once or `--repeat N` times. Supply an ImageIO plugin on the class path for formats the JDK cannot open, such as WebP. An unreadable image stops the run.

## Replaying false reads on generated labels

Run from the checkout with JDK 21. Keep the same JDK and JPEG provider for comparisons.

```sh
mvn -q test-compile
java -XX:ActiveProcessorCount=4 -Xmx1g -cp target/classes:target/test-classes \
  io.github.kamilkrzywanski.barleader.eval.LabelReplay 0 240 >target/labels.tsv
awk -F '\t' 'NF > 4' target/labels.tsv
```

Arguments are the first seed, count, and optional effect mask (default 127).
Rows are in seed order. Each contains the seed, mask, expected type/text,
and found, miss or texture. Each extra field is an unexpected result as
type/hex bytes/reduced mask. Replay a reduced example with the same seed,
count 1 and that mask. Reduction greedily drops one effect at a time
while preserving the unexpected type and text. It does not guarantee a
minimal set. Flags are rotation (1), blur (2), noise (4), right clipping
(8), perspective (16), scratch (32) and JPEG (64). Mask 0 keeps the
original scale and pixel sampling.

Seeds cycle through EAN-13, UPC-A, ITF, Code 128, EAN-8 and random stripes.
A leading-zero EAN-13 is accepted for UPC-A. Inspect unexpected reads
before treating them as bugs, since clipping can expose an actual shorter
symbol and the random stripes can encode one by chance. The search uses
aggressive findAll, with parallelism across frames only. For a held-out
comparison reserve a separate seed interval before tuning. For adjacent
matrix and linear labels also run the BesideFrame cases in Snapshot.

## Checking whether a single-label read is reliable

After test compilation, run the same first seed, count and mask through
`io.github.kamilkrzywanski.barleader.eval.ReadEvidence` instead of LabelReplay.
For example, try `900510 1 7`. The output is TSV with seed, mask and outcome
(empty, right, other). A row per hit then includes format, attempt, the
reader's confidence, source fit, agreement after a half turn, and agreement
after a horizontal half-pixel shift. The shift averages adjacent pixels,
so it can also blur the label. Agreement checks format and text with UPC-A
normalized to EAN-13. The fit measures variance explained by a retail
template on three lines. NaN means unavailable, -1 means no contrast.
Only the outcome column uses the expected label.

The two extra reads are expensive and correlated with the first. Even a
stable hit can be wrong. Treat these as measurements for offline comparisons
on single-label frames. None is a calibrated probability. Reserve a fresh
seed interval to check any proposed cutoff, including losses on correct reads.

## Per image

After ten warm-up reads, each TSV row records the pass, image, elapsed nanoseconds, CPU nanoseconds and bytes allocated on the calling thread, hit count and attempt names in result order. The reader runs sequentially with the normal attempt limit and no time limit. The counters cover `BarcodeReader.read(BufferedImage, ReadOptions)`, including conversion to gray. Loading the file and printing results happen outside the counters. The summary on stderr gives elapsed time percentiles and mean CPU time and allocation. A miss means an empty result. Evaluate correctness separately with [Snapshot](../README.md#measuring).

For comparisons, use the same JVM, heap, images and options for both builds, repeat in reverse order on an idle machine and leave JFR off. Compare rows by pass and relative path. A reduction in allocated bytes can reduce garbage collection even when a read needs the same minimum heap. To measure that limit on large frames, use the four scenarios in `PeakHeap`, for example

```sh
mvn -q -Ppeak-heap test-compile exec:java -Dexec.args="--least FAST_ALL_SEQUENTIAL_PRINT"
```

## By stage

Give `--jfr` a new file name. The profiler keeps the recording and prints a table on stderr. Each stack containing the reader call counts once, under the innermost recognised stage or `other`. The CPU column is a share of execution samples taken every 5 ms. The allocation column is a share of the weights of sampled allocations. These estimates can vary on short runs, and truncated stacks may omit the reader. A missing stage may simply have received no samples. Inspect the recording in JDK Mission Control for individual methods. Keep the stage names in `ProfileReads.stage` in sync when renaming reader methods.

The profiler is a standalone script. The library collects no samples or counters.
