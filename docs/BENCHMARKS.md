# Benchmark rules

A reader tuned on a set of images scores better on that set than on images it has never met. These rules keep the two kinds of number apart.

## Two kinds of sets

**Working sets** are for development: look at the images, compare reads before and after a change, tune on them, pin frames in tests. Every set named in this repository is a working set: Arte-Lab, the zxing-cpp and ZXing samples, KAIST DEAL, BoofCV QR, BarBeR and the synthetic frames. A set stays a working set even if a given change was not tuned on it, because its snapshot results have guided what was kept.

**A final set** only measures. Nothing in the reader may be chosen because of it.

## The final set

- **Do not tune on it.** No threshold, attempt order, time budget or default is chosen from its images or results.
- **Do not look for causes in it.** Nobody working on the reader opens its images to explain a miss or a wrong read, and no issue, test or bug fix is made from them. Look for the same kind of failure in a working set instead.
- **Fix the set before the first run.** The images, labels, scoring rules and reader options are settled before any reader runs on it. Labels come from people reading the digits, not from the output of a reader. Correcting a label afterwards means scoring every reader again, and saying so.
- **Run released versions only**, never a branch, a snapshot build or a pull request. Run each release once. Repeat a run only when it failed for a technical reason.
- **Report totals only**: labels read, wrong texts and the number of images. Do not publish or compare results per image.
- **Publish the result whatever it is**, including when a release is worse than the last one or than another library.
- **Keep it separate.** It shares no image, and where products are known no product, with a working set. Its image list stays out of this repository while it is in use.
- **Retire it when it is spoiled.** If any of these rules is broken, even by accident, it becomes a working set, and a final number needs a new set.

Adding another public benchmark to development does not replace a final set. Once its results guide a change, it is one more working set.

## Publishing a number

- Say which kind of set it comes from. A number from a working set is not accuracy on unseen images, and must not be presented as such.
- Give the version, mode, options and number of images. On a final set add a 95% confidence interval.
- Compare libraries on the same images, with the same labels and scoring. Name their versions and settings, and say if the set was used to tune Barleader.
- Count wrong texts beside the reads, not only the reads.

## Pull requests

A change to the ladder or a decoder comes with a [snapshot before and after](ARCHITECTURE.md#testing-and-measuring) on the working sets. Say which images or sets it was tuned on. Prefer a change that helps several sets over one that wins a few images in one of them, and do not add a rule that fits a single image.

No result from a final set has been published yet. Every accuracy number in the README comes from working sets.
