# Transformed linear labels

These PNGs come from the project's LabelReplay.frame(seed, mask) test generator.
The first two numbers of each filename are the seed and mask. The remaining name
identifies the transformation applied to the 288 × 288 grayscale frame.

- `original` leaves the frame unchanged.
- `turned` rotates it 90 degrees clockwise.
- `margin` adds 16 white pixels on each side.
- `double` repeats each pixel twice on both axes.

The PNG stores the same byte in all three RGB channels so Java and Pillow
convert it back to the original luminance. The tab-separated manifest records
the filename, format and text from the label **before** rendering. Two dashes
mean random bars with no label. All engines use fast mode with findAll enabled.
