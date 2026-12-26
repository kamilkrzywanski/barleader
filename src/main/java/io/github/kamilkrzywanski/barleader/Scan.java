/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.MatrixEvidence.Guard;
import io.github.kamilkrzywanski.barleader.MatrixEvidence.Ring;
import io.github.kamilkrzywanski.barleader.ScanBudget.Logged;
import io.github.kamilkrzywanski.barleader.decode.BitmapDecoder;
import io.github.kamilkrzywanski.barleader.decode.Code128Fit;
import io.github.kamilkrzywanski.barleader.decode.Code39Fit;
import io.github.kamilkrzywanski.barleader.decode.EanCrossCheck;
import io.github.kamilkrzywanski.barleader.decode.EanFit;
import io.github.kamilkrzywanski.barleader.decode.EanHalves;
import io.github.kamilkrzywanski.barleader.decode.HitCollector;
import io.github.kamilkrzywanski.barleader.decode.MaxiLocator;
import io.github.kamilkrzywanski.barleader.decode.Pdf417Fit;
import io.github.kamilkrzywanski.barleader.decode.PixelEan;
import io.github.kamilkrzywanski.barleader.decode.ProfileLines;
import io.github.kamilkrzywanski.barleader.decode.SheetRows;
import io.github.kamilkrzywanski.barleader.decode.SourceCheck;
import io.github.kamilkrzywanski.barleader.decode.StripBands;
import io.github.kamilkrzywanski.barleader.image.BinaryBitmap;
import io.github.kamilkrzywanski.barleader.image.BlackMatrix;
import io.github.kamilkrzywanski.barleader.image.ContentBounds;
import io.github.kamilkrzywanski.barleader.image.Geometry;
import io.github.kamilkrzywanski.barleader.image.GrayImages;
import io.github.kamilkrzywanski.barleader.image.GrayLuminanceSource;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.image.PixelMap;
import io.github.kamilkrzywanski.barleader.image.Transformed;
import io.github.kamilkrzywanski.barleader.locate.RegionLocalizer;
import io.github.kamilkrzywanski.barleader.locate.dm.AztecFit;
import io.github.kamilkrzywanski.barleader.locate.dm.DmFit;
import io.github.kamilkrzywanski.barleader.locate.dm.QrFit;
import io.github.kamilkrzywanski.barleader.locate.dm.TraceMatrix;
import io.github.kamilkrzywanski.barleader.preprocess.Thresholds;
import io.github.kamilkrzywanski.barleader.retail.RetailEngine;
import io.github.kamilkrzywanski.barleader.retail.StackedRows;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Consumer;
import java.util.function.IntBinaryOperator;
import java.util.function.Supplier;

/**
 * Ordered attempts from the spec. Cheap ZXing calls run first so a clean symbol
 * does not pay for thresholds, rotations, or detectors.
 */
final class Scan {
    private final ReadOptions options;
    /**
     * The formats asked for. With findAll, once the steps of fast mode have read something, the steps
     * of aggressive mode after the ±15/±30 angles look for the matrix formats and PDF417 alone.
     */
    private Set<Symbology> symbologies;
    /** Collect separately so extra reads cannot short-circuit the ordinary ladder. */
    private List<BarcodeHit> sheetResults;
    private boolean allowSheet;
    /** Set by {@link #run(GrayU8, GrayU8)}, which knows the image the corners are in. */
    private HitCollector hits = new HitCollector();
    private final RegionLocalizer localizer = new RegionLocalizer();
    /** Limited on large frames by {@link ScanFrame#limit}. */
    private Fanout fanout;
    private final ScanBudget budget;
    /** A read of the candidates first that waits for the variants of the whole frame ({@link #confirmedEarly}). */
    private HitCollector held;
    /** The strongest box's two-line retail read, only for an otherwise empty findAll. */
    private BarcodeHit spareLine;
    /** Crops from the band search, reused by the late unsharp that sits in the gaussian slot. */
    private List<LinearBand.Crop> bandCrops = List.of();
    /** The colour image read, whose brightest and darkest channels fast mode reads last ({@link #channelReads}). */
    private BufferedImage colour;
    /** Raw byte-gray samples in the working frame, without retaining a converted plane. */
    private IntBinaryOperator byteGray;
    /** Non-uniform native pixels, held only for the synchronous aggressive scan. */
    private Chroma.Pixels rgba;
    /**
     * What the first two attempts read ({@link #tryOriginals}), which let it go: ZXing's own luminance of a
     * colour image is a second copy of the frame, 20 MB at 20 megapixels, and was held to the end of the read.
     * Kept here and not in a local, so no frame of the read holds it after them.
     */
    private GrayU8 luma;
    /** Whether {@link #bandCrops} are the crops of {@link BarSegments}, which {@link Deblur} sharpens. */
    private boolean segmentCrops;
    /** Strips of {@link BarStrips} that {@link Code128Fit} reads, the most energy first. */
    private static final int MAX_FIT_STRIPS = 8;
    /**
     * Strips of {@link BarStrips} that {@link EanFit} reads, without findAll and with it. Each of the
     * 69 snapshot photos {@code ean-fit} read in fast mode read on the first or the second strip;
     * with findAll, where a photo holds several symbols, two more read on the third and the fourth.
     */
    private static final int MAX_EAN_FIT_STRIPS = 2;
    private static final int MAX_EAN_FIT_STRIPS_ALL = 4;
    /**
     * Strips of {@link BarStrips} that the linear readers read, the most energy first. Each is an
     * attempt: with eight, the thresholded band crops after them lost 20 of BarBeR's codes to the
     * forty attempts of fast mode, with four 5, and the eight read one code more.
     */
    private static final int MAX_READ_STRIPS = 4;
    /** White pixels around a crop of {@link BarSegments} read again by {@link #rescueJobs}. */
    private static final int CROP_MARGIN = 8;
    /** A crop at least this long on one side is located again by {@link #rescueJobs}. */
    private static final int RELOCATE_SIDE = 360;
    /** Crops {@link BarSegments} finds inside such a crop. */
    private static final int RELOCATE_CROPS = 3;
    /** How many times as long {@link #rescueJobs} samples a crop again from the frame. */
    private static final double LENGTHEN = 1.8;
    /** Symbologies whose readers read the rows of a bitmap and never its black matrix. */
    private static final Set<Symbology> ROW_READERS = EnumSet.of(Symbology.EAN_13, Symbology.EAN_8, Symbology.UPC_A,
            Symbology.UPC_E, Symbology.CODE_39, Symbology.CODE_93, Symbology.CODE_128, Symbology.ITF, Symbology.CODABAR);
    /** {@link BarStrips} of the image, found once for the readers and for {@link Code128Fit}. */
    private List<LinearBand.Crop> barStrips;
    /** The profiles of {@link #barStrips} the fits share, each made when a fit first asks ({@link #stripBands(int)}). */
    private AtomicReferenceArray<StripBands> stripBands;
    /** The crops of {@link BarSegments}, found once ({@link #segments(GrayU8, int)}). */
    private List<LinearBand.Crop> segments;
    /** The matrix of the 2D traces ({@link #trace(GrayU8)}), and the image it is of. */
    private TraceMatrix trace;
    private GrayU8 traced;
    private MatrixEvidence matrixSigns = MatrixEvidence.UNCOLLECTED;
    /** Reuse the hybrid matrix built for PDF417 guards when fitting the original frame. */
    private BlackMatrix frameBlack;
    /** Where the linear readers of the whole-frame variants read ({@link #linearRegions(GrayU8)}). */
    private volatile List<double[]> linearRegions;
    private int segmentLimit;
    /** The frame the regions are in, and how far from its edges a row runs along them ({@link #alongBorder}). */
    private int frameWidth;
    private int frameHeight;
    private double border;
    /** The band along the edges of the frame, as a share of its shorter side, and at least in pixels. */
    private static final double BORDER_SHARE = 0.05;
    private static final double BORDER_MIN = 32;
    /** Rows filled on each side of a row a turned variant reads ({@link #filledRows}). */
    private static final int FILL_MARGIN = 16;
    /** How far, as a share of its longer side, a region of the locators is widened. */
    private static final double REGION_MARGIN = 0.1;

    Scan(ReadOptions options, Fanout fanout) {
        this.options = options;
        this.symbologies = options.symbologies();
        this.fanout = fanout;
        this.budget = new ScanBudget(options);
    }

    List<BarcodeHit> run(BufferedImage image) {
        int[] box = ScanFrame.pageBox(image);
        if (box != null) {
            BufferedImage part = image.getSubimage(box[0], box[1], box[2] - box[0], box[3] - box[1]);
            byteGray = GrayImages.byteSamples(part);
            var planes = GrayImages.convert(part, true, fanout::runAll);
            luma = planes.zxing();
            // The input was large even if the remaining area is tiny. Keep the
            // same concurrency limit and map the results back exactly once.
            var frame = new ScanFrame(planes.gray(), null, true, true);
            return ScanFrame.moved(runFrame(planes.gray(), frame), PixelMap.IDENTITY, box[0], box[1]);
        }
        if (image.getWidth() < 2 || image.getHeight() < 2) {
            return List.of();
        }
        // The reduced read uses only the first plane. On large photos defer
        // the second one until we know whether the original is needed.
        boolean defer = !options.findAll() && ScanFrame.deferLuminance(image.getWidth(), image.getHeight());
        GrayImages.Converted converted = GrayImages.convert(image, !defer, fanout::runAll);
        byteGray = GrayImages.byteSamples(image);
        colour = image;
        GrayU8 gray = converted.gray();
        luma = converted.zxing();
        converted = null;
        return runFrame(gray);
    }

    /**
     * @param gray     what the ladder reads
     * @param original what the first two attempts read: ZXing's own luminance of a colour image,
     *                 or {@code gray} itself for luminance input. Nothing writes to either.
     */
    List<BarcodeHit> run(GrayU8 gray, GrayU8 original) {
        luma = original;
        return runFrame(gray);
    }

    List<BarcodeHit> readRgba(GrayU8 gray, Chroma.Pixels pixels) {
        rgba = pixels;
        return run(gray, gray);
    }

    /** Reads {@code gray}, whose first two attempts read {@link #luma}. */
    private List<BarcodeHit> runFrame(GrayU8 gray) {
        if (gray.width < 2 || gray.height < 2) {
            return List.of();
        }
        // A flat gray plane alone is insufficient. The raw samples may differ
        // after gamma conversion, and equal luma can hide coloured bars.
        if (rgba == null && luma != null && constant(gray) && (gray == luma || constant(luma))
                && (colour == null || GrayImages.singleColour(colour))) {
            return List.of();
        }
        ScanFrame frame = ScanFrame.prepare(gray);
        return runFrame(gray, frame);
    }

    private List<BarcodeHit> runFrame(GrayU8 gray, ScanFrame frame) {
        fanout = frame.limit(fanout);
        BufferedImage deferred = luma == null ? colour : null;
        if (frame.large()) {
            colour = null;
        }
        if (deferred == null) {
            luma = frame.luminance(gray, luma);
        }
        // Only the top-level frame appends the extra results. A crop or a
        // colour projection runs runWhole directly and must not spend an
        // attempt collecting labels that its caller would discard.
        allowSheet = options.findAll() && options.mode() != DecodeMode.QUICK
                && options.eanAddOn() == EanAddOn.IGNORE && wantsEan13OrUpca(options.symbologies());
        GrayU8 work = frame.image();
        if (byteGray != null && frame.box() != null) {
            var samples = byteGray;
            int x0 = frame.box()[0];
            int y0 = frame.box()[1];
            byteGray = (x, y) -> samples.applyAsInt(x + x0, y + y0);
        }
        List<BarcodeHit> found = readReduced(work);
        boolean checkRetail = !found.isEmpty() && options.mode() == DecodeMode.AGGRESSIVE
                && found.get(0).symbology() == Symbology.QR_CODE && symbologies.stream().anyMatch(Symbology::linear);
        if (deferred != null && (found.isEmpty() || checkRetail)) {
            int[] box = frame.box();
            luma = GrayImages.original(box == null ? deferred
                    : deferred.getSubimage(box[0], box[1], work.width, work.height));
        }
        if (found.isEmpty()) {
            found = runWhole(work, null);
            // Never let a weak two-line candidate suppress a later, stronger read.
            if (found.isEmpty() && options.findAll() && spareLine != null && !budget.outOfTime()) {
                HitCollector last = new HitCollector(work, byteGray);
                if (last.add(spareLine) && symbologies.contains(last.list().get(0).symbology()) && !budget.outOfTime()) {
                    found = last.list();
                }
            }
        } else if (checkRetail) {
            // A small EAN beside a QR can disappear when halved. Give the original, including
            // its turned retail rows, the first say before accepting a QR from the copy.
            hits = new HitCollector(work, byteGray);
            tryOriginals(work);
            if (!hits.isEmpty()) {
                found = hits.list();
            }
        }
        // A step that reads a frame as a whole, as the QR trace, may come back with several symbols.
        if (!options.findAll() && found.size() > 1) {
            found = List.of(found.get(0));
        }
        if (allowSheet) {
            readSheet(work, found);
        }
        if (sheetResults != null && !sheetResults.isEmpty()) {
            found = SheetRows.append(work, found, sheetResults);
        }
        // Fit only cached candidates, after every ordinary result including the
        // findAll fallbacks. Like code128Fits, this creates no image variant.
        if (segments != null && options.mode() != DecodeMode.QUICK
                && options.symbologies().contains(Symbology.CODE_128)
                && (found.isEmpty() || options.findAll()) && !budget.outOfTime()) {
            found = fitSegments(work, found);
        }
        return frame.toSource(found);
    }

    private static boolean constant(GrayU8 image) {
        byte first = image.data[0];
        for (byte sample : image.data) {
            if (sample != first) {
                return false;
            }
        }
        return true;
    }

    private void readSheet(GrayU8 gray, List<BarcodeHit> found) {
        if (sheetResults != null || found.size() < 3 || stop()) {
            return;
        }
        int direction = SheetRows.axis(found);
        if (direction < 0) {
            return;
        }
        budget.count();
        sheetResults = SheetRows.read(gray, direction == 1, found, options.symbologies(), budget::outOfTime);
    }

    private List<BarcodeHit> readReduced(GrayU8 work) {
        ScanFrame.Preview preview = ScanFrame.preview(work, options);
        if (preview == null) {
            return List.of();
        }
        Scan scan = new Scan(preview.options().timeBudgetMillis(budget.remainingMillis()), fanout);
        GrayU8 small = preview.small().image();
        List<BarcodeHit> read = scan.runWhole(small, small);
        if (options.mode() == DecodeMode.AGGRESSIVE) {
            // Charge the preview against the same budget, excluding attempts lent to the variants.
            budget.charge(scan.budget);
        }
        return preview.toSource(read);
    }

    /** Reads {@code gray} whole; {@code original} is what its first two attempts read, or null for {@link #luma}. */
    private List<BarcodeHit> runWhole(GrayU8 gray, GrayU8 original) {
        if (original != null) {
            luma = original;
        }
        hits = new HitCollector(gray, byteGray);
        // On 1,200 scratched EANs, waiting for the tail let 66 wrong reads
        // win, versus 9 here. With findAll keep the late search so other
        // symbols still get all the ordinary candidate and variant passes.
        if (options.mode() == DecodeMode.AGGRESSIVE && !options.findAll() && !stop()
                && options.eanAddOn() == EanAddOn.IGNORE && wantsEan13OrUpca(symbologies)
                && interruptedBars(gray)) {
            medianTried = true;
            readMedian(gray, true);
        }
        if (stop()) {
            return hits.list();
        }
        // The first attempts let go of these samples. Java brightens the mid-tones of an 8-bit gray
        // image in the plane of the ladder, so pixels partly covered by bars must be fitted on the originals.
        GrayU8 samples = whole && PixelEan.supports(gray) ? luma : null;
        tryOriginals(gray);
        // A rectified crop would resample subpixel bars. As with the halves, fitting the
        // original samples creates no image variant and should not spend a later variant's slot.
        if (whole && hits.isEmpty() && options.mode() != DecodeMode.QUICK
                && options.eanAddOn() == EanAddOn.IGNORE && wantsEan13OrUpca(symbologies)
                && samples != null && !stop()) {
            EanHalves.Found narrow = PixelEan.read(samples);
            if (narrow != null && !budget.outOfTime()) {
                added(rowHit(Geometry.rotateOrthogonal(gray, 0), narrow, PixelEan.ATTEMPT));
            }
        }
        // The pure decoder uses the bounds of all the ink. With other
        // printing or several symbols, locate the rings before trying crops.
        if (options.mode() == DecodeMode.AGGRESSIVE && symbologies.contains(Symbology.MAXICODE)
                && !stop() && MaxiLocator.supported(gray)
                && hits.list().stream().noneMatch(hit -> hit.symbology() == Symbology.MAXICODE)) {
            budget.count();
            accept(MaxiLocator.detect(gray, options.findAll(), budget::outOfTime));
        }
        List<BarcodeHit> read = ladder(gray);
        // Small, isolated labels may have less than a pixel per module.
        // Fitting the original samples last preserves earlier reads.
        if (whole && read.isEmpty() && options.mode() == DecodeMode.FAST
                && symbologies.contains(Symbology.CODE_128) && !stop()
                && gray.width >= 60 && gray.width <= 350 && gray.height >= 16 && gray.height <= 96) {
            Code128Fit.Found f = Code128Fit.confirmed(new StripBands(gray), budget::outOfTime);
            if (f != null && !budget.outOfTime()) {
                added(new BarcodeHit(f.text(), Symbology.CODE_128,
                        List.of(new ImagePoint(f.left(), f.y()), new ImagePoint(f.right(), f.y())),
                        f.upsideDown() ? 180 : 0, 0.60, "code128-original", null, "", SymbolDetails.of(f.identifier())));
                return hits.list();
            }
        }
        if (!options.findAll() || !whole || wholeTail || read.isEmpty() || options.mode() == DecodeMode.QUICK) {
            return read;
        }
        readTextureBoxes(gray);
        return hits.list();
    }

    /** Whether the steps of aggressive mode after its angles ran on the whole frame, which {@link #readTextureBoxes} then leaves out. */
    private boolean wholeTail;
    private boolean medianTried;
    /** The most boxes {@link #readTextureBoxes} reads, the heaviest first. */
    private static final int TEXTURE_BOXES = 4;
    /** How far around a patch its box reaches, in its width and height. */
    private static final double TEXTURE_MARGIN = 0.15;

    /**
     * With findAll, once something is read, a scan of its own for the matrix formats on each patch that
     * looks like a matrix symbol ({@link TextureBoxes}) and lies under no read. A Data Matrix shows the
     * stop rule no sign, and a blurred or faint QR Code or Aztec Code may show none, so the read ends
     * beside them; a patch is small, and every step of the ladder on it costs little. For a Data Matrix
     * the patch is first read from the gray ({@link DmFit}), and so is the whole frame once it gave one:
     * sheets and labels carry several, too small or too near each other for a patch of their own.
     */
    private void readTextureBoxes(GrayU8 gray) {
        Set<Symbology> formats = EnumSet.copyOf(options.symbologies());
        formats.retainAll(EnumSet.of(Symbology.DATA_MATRIX, Symbology.QR_CODE, Symbology.MICRO_QR, Symbology.AZTEC));
        if (formats.isEmpty() || budget.outOfTime()) {
            return;
        }
        boolean looked = formats.contains(Symbology.DATA_MATRIX)
                && hits.list().stream().anyMatch(hit -> hit.symbology() == Symbology.DATA_MATRIX);
        if (looked) {
            tryDmFit(gray);
        }
        if (budget.outOfTime()) {
            return;
        }
        boolean besideLinear = !looked && (formats.contains(Symbology.AZTEC) || formats.contains(Symbology.QR_CODE))
                && hits.list().stream().anyMatch(hit -> hit.symbology().linear());
        TextureBoxes.Candidates patches = formats.contains(Symbology.DATA_MATRIX) || besideLinear
                ? TextureBoxes.candidates(gray, looked, besideLinear)
                : new TextureBoxes.Candidates(TextureBoxes.find(gray), List.of(), false);
        int read = 0;
        for (TextureBoxes.Box patch : patches.normal()) {
            if (read == TEXTURE_BOXES || budget.outOfTime()) {
                break;
            }
            if (signRead(hits.list(), (patch.x0() + patch.x1()) / 2.0, (patch.y0() + patch.y1()) / 2.0)) {
                continue;
            }
            read++;
            int aroundX = (int) ((patch.x1() - patch.x0()) * TEXTURE_MARGIN);
            int aroundY = (int) ((patch.y1() - patch.y0()) * TEXTURE_MARGIN);
            int[] box = {Math.max(0, patch.x0() - aroundX), Math.max(0, patch.y0() - aroundY),
                    Math.min(gray.width, patch.x1() + aroundX), Math.min(gray.height, patch.y1() + aroundY)};
            if (!looked && formats.contains(Symbology.DATA_MATRIX)) {
                List<BarcodeHit> found = MatrixReader.dmFit(ContentBounds.crop(gray, box), List.of(), true);
                if (!found.isEmpty()) {
                    accept(ScanFrame.moved(found, PixelMap.IDENTITY, box[0], box[1]));
                    continue;
                }
            }
            readBox(gray, box, formats);
        }
        if (patches.small().isEmpty()) {
            return;
        }
        if (patches.faintOnly()) {
            formats.remove(Symbology.DATA_MATRIX);
        }
        if (!besideLinear) {
            formats.retainAll(EnumSet.of(Symbology.DATA_MATRIX));
        }
        readSmallPatches(gray, patches.small(), looked ? TEXTURE_BOXES : 1, formats);
    }

    /** Pixels of context for the local histogram and of white quiet zone outside the crop. */
    private static final int PATCH_CONTEXT = 12;
    private static final int PATCH_PADDING = 10;

    /**
     * A block of print can outweigh a faint Data Matrix and use up the usual crop slots. Give small
     * isolated patches a separate pass after the ordinary reads. Without a Data Matrix on the page
     * try just one. Stretch before padding so the added white border cannot set the contrast.
     */
    private void readSmallPatches(GrayU8 gray, List<TextureBoxes.Box> small, int limit, Set<Symbology> formats) {
        for (TextureBoxes.Box patch : small) {
            if (limit == 0 || budget.outOfTime()) {
                return;
            }
            if (signRead(hits.list(), (patch.x0() + patch.x1()) / 2.0, (patch.y0() + patch.y1()) / 2.0)) {
                continue;
            }
            limit--;
            int[] box = {Math.max(0, patch.x0() - PATCH_CONTEXT), Math.max(0, patch.y0() - PATCH_CONTEXT),
                    Math.min(gray.width, patch.x1() + PATCH_CONTEXT), Math.min(gray.height, patch.y1() + PATCH_CONTEXT)};
            GrayU8 crop = ContentBounds.crop(gray, box);
            Transformed padded = Geometry.pad(GrayImages.stretch(crop), PATCH_PADDING);
            if (formats.contains(Symbology.DATA_MATRIX)) {
                List<BarcodeHit> found = BitmapDecoder.read(padded.image(), PixelMap.IDENTITY, "dm-local", 0, 0.84,
                        EnumSet.of(Symbology.DATA_MATRIX), true, true);
                if (found.isEmpty() && !budget.outOfTime()) {
                    found = MatrixReader.dmFit(padded.image(), List.of(), true);
                }
                if (!found.isEmpty()) {
                    accept(ScanFrame.moved(found, padded.toSource(), box[0], box[1]));
                    continue;
                }
            }
            if ((formats.contains(Symbology.QR_CODE) || formats.contains(Symbology.AZTEC)) && !budget.outOfTime()) {
                List<BarcodeHit> found = MatrixReader.fitPatch(crop, formats, false, budget::outOfTime);
                if (!found.isEmpty()) {
                    accept(ScanFrame.moved(found, PixelMap.IDENTITY, box[0], box[1]));
                } else if (!budget.outOfTime()) {
                    found = MatrixReader.fitPatch(padded.image(), formats, true, budget::outOfTime);
                    accept(ScanFrame.moved(found, padded.toSource(), box[0], box[1]));
                }
            }
        }
    }

    /** Reads {@code box} of {@code gray}, as x0, y0, x1, y1, for {@code formats} with a scan of its own, and takes the hits back into the frame. */
    private void readBox(GrayU8 gray, int[] box, Set<Symbology> formats) {
        GrayU8 part = ContentBounds.crop(gray, box);
        Scan crop = new Scan(options.symbologies(formats).timeBudgetMillis(budget.remainingMillis()), fanout);
        crop.whole = false;
        accept(ScanFrame.moved(crop.runWhole(part, part), PixelMap.IDENTITY, box[0], box[1]));
    }

    /** Whether the original attempt running now reads with its EAN/UPC reader first ({@link #tryOriginals}). */
    private boolean retailFirst;

    private void tryOriginals(GrayU8 gray) {
        GrayU8 luma = this.luma;
        this.luma = null;
        GrayLuminanceSource original = new GrayLuminanceSource(luma);
        // In fast and aggressive mode without findAll the EAN/UPC reader goes first on the original,
        // before the matrix detectors, which took a third of the CPU of fast mode on our sets, searching
        // the hybrid matrix in both polarities on the many photos whose EAN or UPC the original then read.
        // A photo with a QR code or a Data Matrix beside its EAN returns the EAN: of our 9,643 snapshot
        // images 46 return another first symbol in fast mode and 44 in aggressive mode, each with 20 more
        // labelled codes and 20 fewer wrong texts, and the median read takes 39% and 44% less CPU.
        retailFirst = retailFirstApplies();
        tryOriginal(original, false, "original-hybrid", 0.92, options.findAll(), symbologies);
        retailFirst = false;
        // The global binarizer changes only the black matrix. The other linear readers threshold
        // each row on its own histogram whichever binarizer an attempt has, so on the same pixels
        // they read again what the hybrid attempt, which ran them all, read or missed.
        Set<Symbology> matrix = EnumSet.copyOf(symbologies);
        matrix.removeAll(ROW_READERS);
        tryOriginal(original, true, "original-global", 0.84, false, matrix);
        retailTurned(gray, luma);
        checkUpcEHalf(gray);
    }

    /**
     * A slanted row can leave an EAN-13 at the centre guard and read just its left half.
     * The first digit of that half uses odd parity, as on a number-system 1 UPC-E.
     * With findAll the normal candidate pass already checks both lines against the frame.
     * Without it the original used to end the read on a false UPC-E on 48 of 288 rotated
     * EAN-13 frames. Keep that first read unless a confirmed EAN spans the same bars.
     */
    private void checkUpcEHalf(GrayU8 gray) {
        if (options.findAll() || hits.isEmpty() || !symbologies.contains(Symbology.EAN_13)
                || options.eanAddOn() != EanAddOn.IGNORE || budget.attempts() >= options.maxAttempts()) {
            return;
        }
        BarcodeHit first = hits.list().get(0);
        if (first.symbology() != Symbology.UPC_E || !first.text().startsWith("1") || budget.outOfTime()) {
            return;
        }
        List<LinearBand.Crop> boxes = segments(gray, 8);
        if (boxes.isEmpty() || budget.outOfTime()) {
            return;
        }
        budget.count();
        List<BarcodeHit> lines = LineReader.read(gray, boxes, EnumSet.of(Symbology.EAN_13), false, false);
        for (BarcodeHit line : lines) {
            if (hits.leftHalf(first, line) && confirmedEarly(line, gray) && hits.add(line)) {
                return;
            }
        }
    }

    private boolean retailFirstApplies() {
        return options.mode() != DecodeMode.QUICK && !options.findAll();
    }

    /** The EAN/UPC formats {@link #tryOriginals} reads first. */
    private static final Set<Symbology> RETAIL = EnumSet.of(Symbology.EAN_13, Symbology.EAN_8, Symbology.UPC_A, Symbology.UPC_E);

    static boolean retail(Symbology format) {
        return RETAIL.contains(format);
    }

    /**
     * The EAN/UPC reader of the original reads its rows, so a photo turned by 90 degrees returned the
     * QR code, Data Matrix or PDF417 beside its EAN where the same photo held upright returned the EAN.
     * Where the original read only such a symbol, its EAN/UPC reader reads the original turned as well,
     * and an EAN or UPC it reads comes first.
     */
    private void retailTurned(GrayU8 gray, GrayU8 original) {
        if (!retailFirstApplies() || hits.isEmpty() || budget.outOfTime()) {
            return;
        }
        for (BarcodeHit hit : hits.list()) {
            if (hit.symbology().linear()) {
                return;
            }
        }
        Set<Symbology> retail = EnumSet.copyOf(symbologies);
        retail.retainAll(RETAIL);
        if (retail.isEmpty()) {
            return;
        }
        Transformed turned = Geometry.rotateOrthogonal(original, 90);
        budget.count();
        List<BarcodeHit> found = BitmapDecoder.read(turned.image(), turned.toSource(), "original-retail-90", sourceAngle(turned), 0.80, retail,
                false, false, options.eanAddOn());
        if (!found.isEmpty()) {
            HitCollector before = hits;
            hits = new HitCollector(gray, byteGray);
            accept(found);
            if (hits.isEmpty()) {
                hits = before;
            }
        }
    }

    // Dark pixels along a bar see mostly transverse edges. Require enough
    // edges along the bars as well to suggest scratches, in either orientation.
    private static boolean interruptedBars(GrayU8 gray) {
        if (Math.min(gray.width, gray.height) < 48 || Math.max(gray.width, gray.height) > 512) {
            return false;
        }
        int strongX = 0, strongY = 0, ink = 0;
        for (int y = 8; y < gray.height - 8; y += 3) {
            for (int x = 8; x < gray.width - 8; x += 3) {
                int p = gray.get(x, y);
                if (p > 110) {
                    continue;
                }
                ink++;
                if (gray.get(x + 2, y) - p > 80 || gray.get(x - 2, y) - p > 80) {
                    strongX++;
                }
                if (gray.get(x, y + 2) - p > 80 || gray.get(x, y - 2) - p > 80) {
                    strongY++;
                }
            }
        }
        int major = Math.max(strongX, strongY);
        int minor = Math.min(strongX, strongY);
        return ink >= 80 && major * 3 >= ink && major > minor * 2 && minor * 40 >= ink;
    }

    private void readMedian(GrayU8 gray, boolean early) {
        // A scratch can move from digit to digit along the bars. Combine two
        // independent sets of rows before accepting a damaged row's checksum.
        if (hits.isEmpty() && !stop() && options.eanAddOn() == EanAddOn.IGNORE
                && (symbologies.contains(Symbology.EAN_13) || symbologies.contains(Symbology.UPC_A))
                && Math.max(gray.width, gray.height) <= 512) {
            for (int angle : new int[]{0, 90}) {
                if (stop()) {
                    return;
                }
                Transformed source = Geometry.rotateOrthogonal(gray, angle);
                BarcodeHit hit = rowHit(source, StackedRows.read(source.image()), "ean-median");
                if (hit != null && !budget.outOfTime() && (early ? hits.addEarlyMedian(hit) : hits.add(hit))) {
                    // Stop rotating this label, but let findAll search the remaining regions.
                    break;
                }
            }
        }
    }

    /** Run only the stages needed by this mode, preserving the first accepted result. */
    private List<BarcodeHit> ladder(GrayU8 gray) {
        Set<Symbology> variants = variantFormats();
        boolean candidates = !stop() && !variants.isEmpty();
        if (candidates) {
            readFirstCandidates(gray);
        }
        if (options.mode() == DecodeMode.QUICK) {
            restoreHeld();
            return hits.list();
        }

        // The turned variants reuse the thresholds. Later stages still need the halved frame.
        AtomicReferenceArray<Object> built = new AtomicReferenceArray<>(BUILT);
        if (finishOnVariants(gray, built, variants, candidates && options.findAll())) {
            return hits.list();
        }
        if (finishFast(gray, candidates)) {
            return hits.list();
        }
        if (hits.isEmpty() && !stop() && symbologies.contains(Symbology.DATA_MATRIX)) {
            GrayU8 repaired = PrintRepair.apply(gray);
            if (repaired != null) {
                tryGray(repaired, PixelMap.IDENTITY, "dm-print", 0, false,
                        EnumSet.of(Symbology.DATA_MATRIX), 0.72, options.findAll());
            }
            if (stop()) {
                return hits.list();
            }
        }
        Set<Symbology> requested = symbologies;
        readAggressive(gray, built);
        // Blur can hide the bars from both locators. Only after every other read
        // misses, give the sharpened rows one chance without the locator boxes.
        // Keep the expensive band and angle searches gated by shown().
        if (hits.isEmpty() && ScanFrame.pixels(gray) <= SMALL_FRAME && !stop()
                && options.eanAddOn() != EanAddOn.REQUIRE
                && wantsEan13OrUpca(requested) && !wantsEan13OrUpca(symbologies)) {
            int angle = retailAngle(gray);
            if (angle >= 0) {
                readSharpRows(gray, angle, false);
            }
        }
        return hits.list();
    }

    /**
     * Read candidates before whole-frame variants and lend back their attempts. A confirmed single
     * hit can finish here. With findAll, once the candidates cover everything located, we can skip
     * most variants. These used to take half the CPU after the first hit. On 9,643 images this order
     * halved the median fast findAll time with the same texts and let candidates on turned photos
     * run before the variants exhausted the deadline.
     */
    private void readFirstCandidates(GrayU8 gray) {
        linearRegions(gray);
        int spent = budget.attempts();
        readCandidates(gray);
        budget.lendSince(spent);
        // An unconfirmed single result waits for the variants and traces.
        if (!options.findAll() && !hits.isEmpty() && !confirmedEarly(hits.list().get(0), gray)) {
            held = hits;
            hits = new HitCollector(gray, byteGray);
        }
    }

    private void restoreHeld() {
        if (held != null && hits.isEmpty()) {
            hits = held;
        }
    }

    /** Whether the whole-frame variants have settled the read. */
    private boolean finishOnVariants(GrayU8 gray, AtomicReferenceArray<Object> built,
                                     Set<Symbology> variants, boolean multiCandidates) {
        // With findAll, once the original or the candidates read something, the variants leave out
        // the inverted frame and both thresholds of the whole frame, turned or not: on such images
        // of our sets they took 8% of the CPU time of fast mode with findAll and were the first to
        // read 9 values and 5 wrong texts. Without them our sets lose 2 values and 6 wrong texts;
        // on the Tapirscan set with the retail formats every value read stays the same.
        boolean readFirst = multiCandidates && !hits.isEmpty();
        // Where everything the locators found is read but a Data Matrix is among the reads, the variants
        // still read the frame, for Data Matrix alone (dataMatrixRead).
        boolean dataMatrixOnly = false;
        if (multiCandidates) {
            matrixEvidence(gray, built);
            tryPdf417Fit(gray, built);
            if (everythingRead(gray)) {
                lookForDataMatrix(gray);
                if (!dataMatrixRead()) {
                    return true;
                }
                dataMatrixOnly = true;
            }
        }
        if (!stop() && !variants.isEmpty()) {
            // The linear readers of the variants read only the rows across a symbol the linear
            // locators found, and the matrix readers only on a frame that shows their finders:
            // both are found side by side, before the variants run in parallel.
            fanout.runAll(List.of(() -> linearRegions(gray), () -> {
                if (!matrixSigns.collected()) {
                    matrixEvidence(gray, built);
                }
            }));
            if (!multiCandidates) {
                tryPdf417Fit(gray, built);
                if (!hits.isEmpty()) {
                    return true;
                }
            }
            readFrameVariants(gray, built, variants, dataMatrixOnly, readFirst);
        }
        // The illumination and the two thresholds of the frame are read no more: the steps after this
        // point build what they read themselves, and the three frames held 60 MB at 20 megapixels.
        // The halved frame stays for matrixEvidence.
        for (int slot = 0; slot < 3; slot++) {
            built.set(slot, null);
        }
        built.set(STRETCHED, null);
        if (multiCandidates && everythingRead(gray)) {
            lookForDataMatrix(gray);
            return true;
        }
        return false;
    }

    private static final int HALF_SIDE = 800;
    private static final int QUARTER_SIDE = 1400;

    private void readFrameVariants(GrayU8 gray, AtomicReferenceArray<Object> built, Set<Symbology> variants,
                                   boolean dataMatrixOnly, boolean readFirst) {
        Set<Symbology> read = dataMatrixOnly ? EnumSet.of(Symbology.DATA_MATRIX) : gated(variants);
        boolean readVariants = !read.isEmpty();
        List<Callable<List<BarcodeHit>>> jobs = new ArrayList<>();
        // With findAll every variant returns all it reads, as the original does: on a label
        // with a Data Matrix and a PDF417 one symbol a variant would always be the Data Matrix.
        boolean all = options.findAll();
        if (readVariants && !readFirst) {
            jobs.add(() -> readVariant(GrayImages.invert(gray), PixelMap.IDENTITY, "inverted-luma", 0, false, read, 0.86, all));
        }
        if (readVariants) {
            jobs.add(() -> {
                Transformed shifted = Geometry.pad(gray, 4);
                return readVariant(shifted.image(), shifted.toSource(), "pad-4", 0, false, read, 0.82, all);
            });
        }
        // The stretched frame is kept in its slot, not in a local the frame of this method would hold to its end.
        GrayU8 stretched = readVariants ? GrayImages.stretch(gray) : gray;
        boolean stretches = stretched != gray;
        if (stretches) {
            built.set(STRETCHED, stretched);
        }
        stretched = null;
        // On a large frame the stretched frame and the illumination are made again for their turned copies,
        // not kept beside the variants: at 20 megapixels the two held 40 MB through them.
        boolean keep = ScanFrame.keepVariants(gray);
        if (stretches) {
            jobs.add(() -> readVariant(keep ? built(built, STRETCHED, () -> GrayImages.stretch(gray)) : taken(built, STRETCHED, () -> GrayImages.stretch(gray)),
                    PixelMap.IDENTITY, "contrast-stretch", 0, false, read, 0.74, all));
        }
        if (readVariants) {
            jobs.add(() -> readVariant(
                    keep ? built(built, 0, () -> GrayImages.flattenIllumination(gray)) : GrayImages.flattenIllumination(gray),
                    PixelMap.IDENTITY, "illumination", 0, false, read, 0.74, all));
        }
        Set<Symbology> turned = dataMatrixOnly ? EnumSet.noneOf(Symbology.class) : gated(rotationFormats());
        for (int angle : turned.isEmpty() ? new int[0] : new int[]{90, 180, 270}) {
            jobs.add(() -> {
                Transformed rotated = Geometry.rotateOrthogonal(gray, angle,
                        filledRows(turned, Geometry.orthogonalMap(gray.width, gray.height, angle), gray, angle));
                return readVariant(rotated.image(), rotated.toSource(), "rotate-" + angle, sourceAngle(rotated), false,
                        turned, 0.80, options.findAll());
            });
        }
        if (readVariants && !readFirst) {
            jobs.add(() -> readVariant(
                    GrayImages.luma(built(built, 1, () -> Thresholds.meanBits(gray))),
                    PixelMap.IDENTITY, "adaptive-mean", 0, true, read, 0.68, all));
            jobs.add(() -> readVariant(
                    GrayImages.luma(built(built, 2, () -> Thresholds.otsuBits(gray))),
                    PixelMap.IDENTITY, "otsu", 0, true, read, 0.68, all));
        }
        if (readVariants && Math.min(gray.width, gray.height) <= 900 && Geometry.withinPixelBudget(gray.width, gray.height, 2.0)) {
            jobs.add(() -> {
                Transformed scaled = Geometry.scale(gray, 2.0);
                return readVariant(scaled.image(), scaled.toSource(), "scale-2", 0, false, read, 0.80, all);
            });
        }
        // The other way round for a large photo: a symbol blurred over several pixels reads
        // once a box average has shrunk the blur. On BarBeR this reads 47 more labelled codes
        // in fast mode, EAN-13 on Muenster and ZVZ, ten ZVZ PDF417 and a few QR codes; the
        // pyramid of aggressive mode, by threes, reads few of them. Halving starts at a shorter
        // side of 800, so the 1152×864 Arte-Lab frames get it too: 24 more labelled EAN-13 in
        // fast mode, and nothing that read before is lost.
        for (int factor : new int[]{2, 4}) {
            if (readVariants && Math.min(gray.width, gray.height) >= (factor == 2 ? HALF_SIDE : QUARTER_SIDE)) {
                jobs.add(() -> {
                    Transformed smaller = factor == 2
                            ? built(built, 3, () -> Geometry.boxDownscaled(gray, 2))
                            : Geometry.boxDownscaled(gray, factor);
                    return readVariant(smaller.image(), smaller.toSource(), "downscale-" + factor, 0, false,
                            read, 0.78, all);
                });
            }
        }
        runAttempts(jobs);
        readMoreDataMatrix(gray, built, readFirst);
        if (!dataMatrixOnly) {
            readTurnedVariants(gray, built, stretches, readFirst);
        }
    }

    private void readTurnedVariants(GrayU8 gray, AtomicReferenceArray<Object> built, boolean stretches, boolean readFirst) {
        boolean all = options.findAll();
        // The variants scan rows only, and rotate-90 turns only the original: a vertical symbol
        // that needs a threshold, the illumination or the halved frame was lost. Turned by 90
        // degrees as well, for the linear formats, they read 57 more snapshot images in fast
        // mode, and of 930 photos turned by 90 degrees 827 read instead of 805. They come last,
        // and like the fits they take no attempt slot, so the steps after them keep theirs.
        Set<Symbology> across = gated(rotationFormats());
        if (!across.isEmpty() && (hits.isEmpty() || all) && !budget.outOfTime()) {
            List<Callable<List<BarcodeHit>>> crossed = new ArrayList<>();
            // Each turned copy takes its frame out of the slot: once read, nothing reads it again.
            if (stretches) {
                crossed.add(() -> readTurned(taken(built, STRETCHED, () -> GrayImages.stretch(gray)), PixelMap.IDENTITY, "contrast-stretch-90", false, across, 0.72, all));
            }
            crossed.add(() -> readTurned(taken(built, 0, () -> GrayImages.flattenIllumination(gray)), PixelMap.IDENTITY, "illumination-90", false, across, 0.72, all));
            if (!readFirst) {
                crossed.add(() -> readTurned(GrayImages.luma(taken(built, 1, () -> Thresholds.meanBits(gray))), PixelMap.IDENTITY, "adaptive-mean-90", true, across, 0.66, all));
                crossed.add(() -> readTurned(GrayImages.luma(taken(built, 2, () -> Thresholds.otsuBits(gray))), PixelMap.IDENTITY, "otsu-90", true, across, 0.66, all));
            }
            if (Math.min(gray.width, gray.height) >= HALF_SIDE) {
                crossed.add(() -> {
                    Transformed smaller = built(built, 3, () -> Geometry.boxDownscaled(gray, 2));
                    return readTurned(smaller.image(), smaller.toSource(), "downscale-2-90", false, across, 0.76, all);
                });
            }
            // The padded and quartered frames were read upright only, so a vertical symbol that only
            // they read was lost although the same photo held upright gave it. They come last, on the
            // same sizes as upright. The doubled frame turned read nothing more on any of our sets and
            // scans four times the pixels, so it stays upright only.
            crossed.add(() -> {
                Transformed shifted = Geometry.pad(gray, 4);
                return readTurned(shifted.image(), shifted.toSource(), "pad-4-90", false, across, 0.80, all);
            });
            if (Math.min(gray.width, gray.height) >= QUARTER_SIDE) {
                crossed.add(() -> {
                    Transformed smaller = Geometry.boxDownscaled(gray, 4);
                    return readTurned(smaller.image(), smaller.toSource(), "downscale-4-90", false, across, 0.76, all);
                });
            }
            // A light symbol on a dark ground, as on a can, read upright only from the inverted frame.
            if (!readFirst) {
                crossed.add(() -> readTurned(GrayImages.invert(gray), PixelMap.IDENTITY, "inverted-luma-90", false, across, 0.84, all));
            }
            fanout.inOrder(crossed, () -> budget.outOfTime() || !all && !hits.isEmpty(), found -> {
                if (found != null) {
                    accept(found);
                }
            });
        }
    }

    /** Finish fast mode, or return false to continue with the aggressive stages. */
    private boolean finishFast(GrayU8 gray, boolean candidates) {
        boolean multiCandidates = candidates && options.findAll();
        // A miss of the variants still looks for tilted linear strips: first the patches of bars
        // of BarStrips at their own angle, then the crops of BarSegments, then the fits to the
        // gray profile, EAN halves and the colour channels. Aggressive mode takes these steps too,
        // before its own, and its own get the attempts these took on top of their budget: on the
        // snapshot images it read fewer KAIST and BarBeR photos than fast mode, and on the public
        // tapirscan benchmark it missed 48 turned and 28 vertical photos fast mode read.
        // Read first, the candidates leave these steps independent of each other: they then run
        // side by side (readMissed).
        boolean together = candidates && !options.findAll() && hits.isEmpty();
        if (together) {
            readMissed(gray);
        } else {
            runTraces(gray);
            restoreHeld();
        }
        if (multiCandidates && everythingRead(gray)) {
            return true;
        }
        int before = budget.attempts();
        if (!together) {
            tryQrFit(gray);
            tryAztecFit(gray);
            if ((hits.isEmpty() || options.findAll()) && !stop()) {
                if (!candidates) {
                    readCandidates(gray);
                }
                tryDeblurredBands(gray);
            }
            if (multiCandidates && everythingRead(gray)) {
                return true;
            }
            tryCode128Fit(gray);
            tryCode39Fit(gray);
            tryEanFit(gray);
            tryEanHalves(gray);
            tryColourChannels();
            // The boxes of readTextureBoxes had this step before their scan.
            if (hits.isEmpty() && whole) {
                tryDmFit(gray);
            }
        }
        if (options.mode() == DecodeMode.FAST) {
            return true;
        }
        budget.lendSince(before);
        if (hits.isEmpty() && (colour != null || rgba != null) && !stop() && budget.attempts() < options.maxAttempts()) {
            GrayU8 projected = rgba == null ? Chroma.project(colour, gray, budget::outOfTime)
                    : Chroma.project(rgba, gray, budget::outOfTime);
            if (projected != null) {
                readProjection(projected);
                if (hits.isEmpty() && !stop() && budget.attempts() < options.maxAttempts()) {
                    readProjection(GrayImages.invert(projected));
                }
            }
        }
        return stop();
    }

    // A projected frame has its own contrast and format evidence. Use the
    // normal fast checks, with at most five attempts per polarity charged
    // to this scan. The child has no colour input and cannot recurse.
    private void readProjection(GrayU8 image) {
        int remaining = options.maxAttempts() - budget.attempts();
        if (remaining <= 0 || stop()) {
            return;
        }
        ReadOptions limited = options.mode(DecodeMode.FAST)
                .maxAttempts(Math.min(5, remaining)).timeBudgetMillis(budget.remainingMillis());
        Scan retry = new Scan(limited, fanout);
        List<BarcodeHit> read = retry.runWhole(image, image);
        budget.charge(retry.budget);
        if (!budget.outOfTime()) {
            for (BarcodeHit hit : read) {
                hits.add(new BarcodeHit(hit.text(), hit.symbology(), hit.corners(), hit.orientationDegrees(),
                        Math.min(hit.confidence(), 0.72), "chroma-" + hit.attempt(), hit.bytes(), hit.addOn(), hit.details()));
            }
        }
    }

    private void readAggressive(GrayU8 gray, AtomicReferenceArray<Object> built) {
        // With a hit, only findAll gets this far. A miss needs evidence to narrow the next steps.
        if (!matrixSigns.collected()) {
            linearRegions(gray);
            matrixEvidence(gray, built);
        }
        // Capture this before the angles. A first hit at an angle must leave all formats eligible.
        boolean fastRead = !hits.isEmpty();
        if (fastRead) {
            // With findAll, continuing after every located symbol was covered added duplicates
            // and false reads. Stopping here kept every value on our sets, removed six wrong texts
            // and cut median aggressive findAll CPU time by two thirds.
            if (everythingRead(gray)) {
                return;
            }
        } else {
            // After a miss, search only for formats the frame shows signs of. LinearBand alone
            // took 10% of aggressive findAll CPU time, mostly on photos without a barcode.
            symbologies = shown(gray);
            if (symbologies.isEmpty()) {
                return;
            }
        }

        if (!stop() && tryProjectedCode128(gray)) {
            return;
        }
        readAngles(gray, fastRead);
        if (fastRead && finishOnMatrixRegions(gray)) {
            return;
        }
        // The band crops often spend the last attempt. Fit the sharpened rows before them,
        // like the halves without an extra attempt slot, so the last scale still runs.
        if (hits.isEmpty() && !stop() && options.eanAddOn() != EanAddOn.REQUIRE
                && wantsEan13OrUpca(symbologies) && ScanFrame.pixels(gray) <= 2_000_000) {
            readSharpRows(gray, 0, true);
            if (hits.isEmpty() && !stop()) {
                readSharpRows(gray, 90, true);
            }
        }
        if (!medianTried) {
            readMedian(gray, false);
        }
        wholeTail = true;
        if (fanout.parallel()) {
            readTailSideBySide(gray);
        } else {
            // The ninth band crop needs a slot the later steps would spend.
            if ((hits.isEmpty() || options.findAll()) && !stop()) {
                tryLinearBands(gray);
            }
            tailSteps(gray, Runnable::run);
        }
        if ((hits.isEmpty() || options.findAll()) && !stop()) {
            GrayU8 inverted = GrayImages.invert(gray);
            runTraces(inverted);
        }
        if (hits.isEmpty() && symbologies.contains(Symbology.AZTEC) && Math.min(gray.width, gray.height) >= 15
                && ScanFrame.pixels(gray) <= SMALL_FRAME && !stop()) {
            retryAztec(gray);
        }
    }

    private static boolean wantsEan13OrUpca(Set<Symbology> formats) {
        return formats.contains(Symbology.EAN_13) || formats.contains(Symbology.UPC_A);
    }

    /**
     * A soft barcode can lose its individual edges but still vary more across the
     * bars than along them. Sampling every third pixel can alias narrow bars
     * or overcount the horizontal edges of a short label. Require
     * a quarter more contrast on one axis to avoid sharpening most empty frames.
     */
    private static int retailAngle(GrayU8 gray) {
        int across = 0;
        int down = 0;
        for (int y = 1; y < gray.height - 1; y++) {
            for (int x = 1; x < gray.width - 1; x++) {
                across += Math.abs(gray.get(x - 1, y) - gray.get(x + 1, y));
                down += Math.abs(gray.get(x, y - 1) - gray.get(x, y + 1));
            }
        }
        if (across > 1.25 * down) {
            return 0;
        }
        return down > 1.25 * across ? 90 : -1;
    }

    /**
     * Sharpen only across the bars. The narrow filter recovers small labels, the
     * wider one recovers more defocused bars, and the strongest one is last
     * because it also amplifies noise. Never combine votes from different filters.
     */
    private void readSharpRows(GrayU8 gray, int angle, boolean restrict) {
        Transformed source = Geometry.rotateOrthogonal(gray, angle);
        GrayU8 image = source.image();
        boolean[] rows = restrict ? linearRows(image.width, image.height, source.toSource()) : null;
        for (int radius : new int[]{2, 4, 1}) {
            if (stop()) {
                return;
            }
            int amount = switch (radius) {
                case 2 -> 3;
                case 4 -> 1;
                default -> 5;
            };
            GrayU8 sharp = GrayImages.unsharpHorizontal(image, radius, amount);
            if (budget.outOfTime()) {
                return;
            }
            BinaryBitmap bitmap = BinaryBitmap.hybrid(new GrayLuminanceSource(sharp)).restrictRows(rows);
            EanHalves.Found found = EanHalves.repeated(bitmap);
            if (found != null && found.right() - found.left() + 1 < 2 * 95 && !budget.outOfTime()) {
                found = checkNarrowBars(image, rows, found);
            }
            BarcodeHit hit = rowHit(source, found, "ean-sharp");
            if (hit != null && !budget.outOfTime() && hits.add(hit)) {
                return;
            }
        }
    }

    /**
     * Below two pixels per module several sharpened rows can share the same misplaced
     * edges. Try a gentler one-pixel mask. Each candidate must pass the three-row
     * rule independently. Change the text only if the two reads cover the same span
     * and the unmodified bars clearly favour the alternative on the first scan line.
     */
    private EanHalves.Found checkNarrowBars(GrayU8 image, boolean[] rows, EanHalves.Found first) {
        GrayU8 sharp = GrayImages.unsharpHorizontal(image, 1, 3);
        if (budget.outOfTime()) {
            return first;
        }
        var bitmap = BinaryBitmap.hybrid(new GrayLuminanceSource(sharp)).restrictRows(rows);
        var other = EanHalves.repeated(bitmap);
        if (budget.outOfTime() || other != null && other.text().equals(first.text())) {
            return first;
        }
        double left = first.left();
        double right = first.right();
        int y = first.row();
        double[] box = {left, y - 2, right, y - 2, right, y + 2, left, y + 2};
        double fit = SourceCheck.fit(image, box, first.text());
        // A low score alone also occurs on valid photos with uneven illumination.
        // Use it to request more evidence, never as a veto.
        if (other == null && fit < 0.85 && !budget.outOfTime()) {
            other = interpolatedRows(image, first);
        }
        if (other == null || other.text().equals(first.text())
                || Math.abs(left - other.left()) > 2 || Math.abs(right - other.right()) > 2
                || budget.outOfTime()) {
            return first;
        }
        return SourceCheck.fit(image, box, other.text()) > fit + 0.05 ? other : first;
    }

    /** Put a sample halfway between adjacent pixels before sharpening. Keep original
     * rows distinct and bound this retry to the candidate plus its quiet zones. */
    private static EanHalves.Found interpolatedRows(GrayU8 image, EanHalves.Found first) {
        int left = Math.max(0, (int) first.left() - 24);
        int right = Math.min(image.width, (int) Math.ceil(first.right()) + 25);
        int reach = (int) Math.ceil((first.right() - first.left() + 1) / 4);
        int top = Math.max(0, first.row() - reach);
        int bottom = Math.min(image.height, first.row() + reach + 1);
        GrayU8 strip = new GrayU8(2 * (right - left) - 1, bottom - top);
        for (int y = top; y < bottom; y++) {
            for (int x = left; x < right; x++) {
                int value = image.get(x, y);
                strip.set(2 * (x - left), y - top, value);
                if (x + 1 < right) {
                    strip.set(2 * (x - left) + 1, y - top, (value + image.get(x + 1, y) + 1) / 2);
                }
            }
        }
        GrayU8 sharp = GrayImages.unsharpHorizontal(strip, 3, 5);
        var hit = EanHalves.repeated(BinaryBitmap.hybrid(new GrayLuminanceSource(sharp)));
        return hit == null ? null : new EanHalves.Found(hit.text(), left + hit.left() / 2,
                left + hit.right() / 2, top + hit.row(), hit.upsideDown());
    }

    /**
     * Blur can hide the bullseye itself. On a small frame try the gray fit again even
     * without a ring. Smooth the noise once, then emphasize narrow and broad edges in
     * turn. Run last so the attempts never displace a read of another format.
     */
    private void retryAztec(GrayU8 gray) {
        GrayU8 smooth = MatrixReader.smooth(gray);
        for (int pass = 0; pass < 3 && hits.isEmpty() && !stop(); pass++) {
            budget.count();
            GrayU8 sharp = switch (pass) {
                case 0 -> MatrixReader.sharpen(smooth, 1, 6);
                case 1 -> MatrixReader.sharpen(smooth, 4, 1);
                default -> MatrixReader.sharpen(smooth, 2, 6);
            };
            if (!budget.outOfTime()) {
                accept(MatrixReader.aztecFit(sharp, TraceMatrix.of(sharp), List.of(), options.findAll(), "aztec-fit-sharp"));
            }
        }
    }

    private void readAngles(GrayU8 gray, boolean fastRead) {
        // Angle recovery before thresholds: a 30°–50° linear symbol is one rotation away,
        // and the Sauvola / quad work below is much more expensive.
        // The four rotations do not depend on each other. Results are still applied from
        // -15 upward, so a hit on an earlier angle still hides a later one.
        // With findAll, once fast mode has read something, they run only while a box or strip of the
        // linear locators lies unread at least TILTED degrees off level and upright, or a PDF417 sign
        // lies unread (unreadTilted): a symbol nearer level is read level by the steps before, and
        // turned by 15 or 30 degrees it only leans the other way. On the 3,370 images of our sets that
        // fast mode read and aggressive mode still ran on, the angles read two wrong EAN-13 and no
        // value beside boxes nearer level; every value of the Tapirscan set with the retail formats
        // and of the synthetic frames, a blurred EAN-13 tilted 30° to 45° among them, stays the same.
        Set<Symbology> tilted = rotationFormats();
        if (!stop() && !tilted.isEmpty() && (!fastRead || unreadTilted(gray))) {
            List<Callable<List<BarcodeHit>>> angles = new ArrayList<>();
            for (double angle : new double[]{-15.0, 15.0, -30.0, 30.0}) {
                if (!Geometry.rotationFits(gray.width, gray.height, angle)) {
                    continue;
                }
                double degrees = angle;
                angles.add(() -> {
                    Transformed rotated = Geometry.rotate(gray, degrees);
                    return readImage(rotated.image(), rotated.toSource(), "rotate-" + degrees, sourceAngle(rotated), false,
                            tilted, 0.72, false);
                });
            }
            runAttempts(angles);
        }
    }

    private boolean finishOnMatrixRegions(GrayU8 gray) {
        // With findAll, once the steps of fast mode have read something, the rest of aggressive mode
        // looks for the matrix formats and PDF417 alone, and with none of them asked for it ends here.
        // The angles above still look for every format: a second linear symbol tilted 30°–45° and
        // blurred, beside one that fast mode read, is read by them alone. On our 9,643 snapshot images
        // that loses one Code 39 value and four wrong texts and adds one QR code that is not labelled;
        // on the Tapirscan set with the retail formats every value read stays the same, and aggressive
        // mode with findAll takes less than half the CPU.
        // It ends here as well when every QR finder ring, Aztec bullseye and PDF417 sign that
        // everythingRead counts lies under a read: the locators then left only linear boxes unread,
        // and the rest does not look for linear formats. On the 1,350 such images of our snapshot
        // sets it read one value, a QR code of BoofCV under bright spots whose finder rings were not
        // found, and no other read changes; ended here, aggressive mode with findAll takes 11% less
        // CPU time on our sets.
        // Where only QR finder rings and Aztec bullseyes lie unread, in boxes of at most CROP_SHARE of
        // the frame together (unreadRingBoxes), scans of their own read those boxes, for the matrix
        // formats, in place of the rest on the whole frame: one box around all of them read two more QR
        // codes of BoofCV and three QR codes that are not labelled, of shops and makers on KAIST
        // packaging, and aggressive mode with findAll took 14% less CPU time on our sets.
        symbologies = twoDimensional();
        List<BarcodeHit> read = covering(hits.list(), gray);
        if (symbologies.isEmpty() || matrixSignsRead(read)) {
            return true;
        }
        List<int[]> boxes = whole ? unreadRingBoxes(gray, read) : List.of();
        if (!boxes.isEmpty()) {
            for (int[] box : boxes) {
                readBox(gray, box, symbologies);
            }
            return true;
        }
        return false;
    }

    /**
     * The steps of aggressive mode from the linear bands to the localizer, side by side: each step
     * runs as a job that logs its attempts instead of counting them, as if nothing stopped it, and
     * the calling thread replays the logs in the order of one after another, counting each attempt
     * and taking its reads while the ladder goes on. A step's choices depend on nothing but whether
     * the ladder stopped, and once stopped it stays so, so the same attempts count with the same
     * reads. The bands are found first, as later steps read their crops.
     */
    private void readTailSideBySide(GrayU8 gray) {
        budget.beginTail();
        List<Callable<List<Logged>>> steps = new ArrayList<>();
        Set<Symbology> bandFormats = linearFormats();
        if ((hits.isEmpty() || options.findAll()) && !stop() && !bandFormats.isEmpty()) {
            boolean extra = BandReader.useExtras(gray);
            List<LinearBand.Crop> crops = LinearBand.find(gray, fanout);
            bandCrops = crops;
            segmentCrops = false;
            BandReader reader = bandReader();
            for (int index = 0; index < crops.size(); index++) {
                LinearBand.Crop crop = crops.get(index);
                int at = index;
                steps.add(budget.logging(() -> reader.readCrop(crop, at, bandFormats, extra)));
            }
        }
        tailSteps(gray, step -> steps.add(budget.logging(step)));
        budget.runTail(steps, fanout, this::stop, this::replay);
    }

    /** The same ordered steps run inline or as jobs whose results the caller replays. */
    private void tailSteps(GrayU8 gray, Consumer<Runnable> schedule) {
        schedule.accept(() -> tryDownscale(gray));
        schedule.accept(() -> tryTiles(gray));
        Once<GrayU8> firstSauvola = new Once<>(() -> Thresholds.sauvola(gray, 0));
        schedule.accept(() -> {
            for (int i = 0; i < 2 && !stop(); i++) {
                GrayU8 image = i == 0 ? firstSauvola.get() : Thresholds.sauvola(gray, i);
                if (image == null) {
                    break;
                }
                tryBinary(image, "sauvola-" + i, false, 0.68);
            }
        });
        schedule.accept(() -> {
            if (!stop() && Geometry.withinPixelBudget(gray.width, gray.height, 1.5)) {
                Transformed scaled = Geometry.scale(gray, 1.5);
                tryGray(scaled.image(), scaled.toSource(), "scale-1.5", 0, false, false, 0.80, false);
            }
        });
        schedule.accept(() -> {
            // This is attempt 100 on Foto(799) and Foto(848). Keep it ahead of refinement.
            if (!stop() && gray.width * (long) gray.height > 800L * 800L && Geometry.withinPixelBudget(gray.width, gray.height, 0.5)) {
                Transformed scaled = Geometry.scale(gray, 0.5);
                tryGray(scaled.image(), scaled.toSource(), "scale-0.5", 0, false, false, 0.80, false);
            }
        });
        schedule.accept(() -> {
            if (!stop()) {
                Set<Symbology> linear = linearFormats();
                if (!options.findAll() && !bandCrops.isEmpty() && !linear.isEmpty()) {
                    LinearBand.Crop crop = bandCrops.get(0);
                    GrayU8 sharp = GrayImages.unsharpHorizontal(crop.image(), 4, 4.0);
                    tryGray(GrayImages.binaryToLuma(Thresholds.otsu(sharp)), crop.toSource(), "linear-band-us4-otsu", crop.degrees(),
                            true, linear, 0.70, false);
                } else {
                    tryBinary(Thresholds.gaussian(gray), "adaptive-gaussian", false, 0.68);
                }
            }
        });
        schedule.accept(() -> {
            if (!stop()) {
                refineMissedBands(linearFormats());
            }
        });
        schedule.accept(() -> {
            if (stop() || twoDimensional().isEmpty()) {
                return;
            }
            GrayU8 sauvola = firstSauvola.get();
            if (!stop() && sauvola != null) {
                int index = 0;
                for (GrayU8 variant : Thresholds.morphology(sauvola)) {
                    tryBinary(variant, "morph-" + index, true, 0.64);
                    index++;
                }
            }
        });
        schedule.accept(() -> locate(gray));
    }

    /** The attempts of a logged step, counted and taken as they were made, until the ladder stops. */
    private void replay(List<Logged> log) {
        for (Logged entry : log) {
            if (stop()) {
                budget.stopTail();
                return;
            }
            budget.count();
            switch (entry.kind()) {
                case Logged.READ -> accept(entry.read());
                case Logged.BAND -> acceptBand(entry.read());
                default -> {
                    if (entry.hit() != null) {
                        hits.add(entry.hit());
                    }
                }
            }
        }
    }

    /**
     * Deskewed linear strips. Matrix and PDF417 stay off so a crop cannot invent a stacked code.
     * Hybrid, stretch, Otsu, and local mean run on every crop. The tight window repeats hybrid
     * and Otsu only. On a photo of at most one megapixel, fourteen extra attempts sit on
     * crops that still missed: unsharp on the first crop, percentile cuts at 35, 45 and 50,
     * a local mean of its sharpest rows, one unsharp of that average, a sharp-row average
     * cut at 50 and at 40, a radius-2 unsharp of that average on the second crop, and on
     * the third crop the sharp-row average plus its per-column median and darkest pixel.
     * Unsharp-then-Otsu is the fourth crop and one 2× Otsu is the fifth tight window.
     * After scale 0.5, the old gaussian slot sharpens the first crop when a band search
     * ran. Morphology still follows a miss. On the fullest 1152×864 miss, scale 0.5
     * is attempt 100 and still runs. One more decode in front of it would drop Foto(799)
     * and Foto(848). Larger photos skip the extras.
     */
    private void tryLinearBands(GrayU8 gray) {
        Set<Symbology> formats = linearFormats();
        if (formats.isEmpty()) {
            return;
        }
        boolean extra = BandReader.useExtras(gray);
        List<LinearBand.Crop> crops = LinearBand.find(gray, fanout);
        bandCrops = crops;
        segmentCrops = false;
        BandReader reader = bandReader();
        for (int index = 0; index < crops.size(); index++) {
            if (stop()) {
                return;
            }
            reader.readCrop(crops.get(index), index, formats, extra);
        }
    }

    /**
     * Code 128 with modules of about a pixel, fitted on the strips of {@link BarStrips}, as the last
     * step of a read that found nothing, or with findAll also beside what it found, such as a
     * parcel's order number. It decodes no variant of the image, so the attempt budget
     * does not stop it and it takes no attempt from the ladder: on BarBeR's ParcelBar photos the
     * band reads of fast mode use up all forty. The time budget still stops it.
     */
    private void tryCode128Fit(GrayU8 gray) {
        if (!hits.isEmpty() && !options.findAll() || !symbologies.contains(Symbology.CODE_128) || budget.outOfTime()) {
            return;
        }
        fanout.inOrder(code128Fits(gray, List.copyOf(hits.list())), () -> budget.outOfTime() || !options.findAll() && !hits.isEmpty(),
                this::added);
    }

    /**
     * {@link #tryCode128Fit} on each strip, side by side, a fit beside {@code before} only as
     * {@link #besideHits} lets it. A strip under a read of {@code before} the frame confirms, as
     * {@link #everythingRead} asks one to lie, is not fitted: the fits of findAll took a tenth of
     * its CPU time on our sets, more than half of it on strips across codes read, and without
     * those each of the 9643 images read the same hits, in the same places and from the same
     * attempts.
     */
    private List<Callable<BarcodeHit>> code128Fits(GrayU8 gray, List<BarcodeHit> before) {
        if (noCrops(gray)) {
            return List.of();
        }
        List<LinearBand.Crop> strips = barStrips(gray);
        List<BarcodeHit> read = before.isEmpty() ? List.of() : covering(before, gray);
        List<Callable<BarcodeHit>> fits = new ArrayList<>(strips.size());
        for (int i = 0; i < strips.size(); i++) {
            int index = i;
            if (anyCovers(read, strips.get(i))) {
                continue;
            }
            fits.add(() -> {
                Code128Fit.Found found = Code128Fit.read(stripBands(index), within());
                return found == null || !before.isEmpty() && !besideHits(found.text(), before)
                        ? null : code128Hit(strips.get(index), found, "code128-fit");
            });
        }
        return fits;
    }

    /** Code 39 with narrow bars of about a pixel, as {@link #tryCode128Fit} reads Code 128. */
    private void tryCode39Fit(GrayU8 gray) {
        if (!hits.isEmpty() && !options.findAll() || !symbologies.contains(Symbology.CODE_39) || budget.outOfTime()) {
            return;
        }
        fanout.inOrder(code39Fits(gray, List.copyOf(hits.list())), () -> budget.outOfTime() || !options.findAll() && !hits.isEmpty(),
                this::added);
    }

    /** {@link #tryCode39Fit} on each strip that no read of {@code before} lies across, as {@link #code128Fits}. */
    private List<Callable<BarcodeHit>> code39Fits(GrayU8 gray, List<BarcodeHit> before) {
        if (noCrops(gray)) {
            return List.of();
        }
        List<LinearBand.Crop> strips = barStrips(gray);
        List<BarcodeHit> read = before.isEmpty() ? List.of() : covering(before, gray);
        List<Callable<BarcodeHit>> fits = new ArrayList<>(strips.size());
        for (int i = 0; i < strips.size(); i++) {
            int index = i;
            if (anyCovers(read, strips.get(i))) {
                continue;
            }
            fits.add(() -> {
                Code39Fit.Found found = Code39Fit.read(stripBands(index));
                return found == null || !before.isEmpty() && !besideHits(found.text(), before)
                        ? null : code39Hit(strips.get(index), found);
            });
        }
        return fits;
    }

    private static BarcodeHit code39Hit(LinearBand.Crop strip, Code39Fit.Found found) {
        PixelMap map = strip.toSource();
        return new BarcodeHit(
                found.text(),
                Symbology.CODE_39,
                List.of(map.toSource(found.left(), found.y()), map.toSource(found.right(), found.y())),
                Math.floorMod(strip.degrees() + (found.upsideDown() ? 180 : 0), 360),
                0.60,
                "code39-fit"
        );
    }

    /** What runs the pieces of one job side by side on the reader's pool, or null for one after another. */
    private Consumer<List<Runnable>> within() {
        return fanout.parallel() ? fanout::runAll : null;
    }

    private List<BarcodeHit> fitSegments(GrayU8 gray, List<BarcodeHit> found) {
        List<BarcodeHit> result = found;
        for (int i = 0; i < Math.min(4, segments.size()) && !budget.outOfTime(); i++) {
            LinearBand.Crop crop = segments.get(i);
            if (crop.width() < 90 || crop.width() > 350 || crop.height() < 16 || crop.height() > 96
                    || crop.width() < 2 * crop.height() || anyCovers(result, crop)) {
                continue;
            }
            var fit = Code128Fit.segment(crop.image(), gray, crop.toSource(), budget::outOfTime);
            if (fit == null || budget.outOfTime() || !besideHits(fit.text(), result)
                    || !result.isEmpty() && fit.text().length() < 10) {
                continue;
            }
            BarcodeHit hit = code128Hit(crop, fit, "code128-segment");
            if (!options.findAll()) {
                return List.of(hit);
            }
            if (result == found) {
                result = new ArrayList<>(found);
            }
            result.add(hit);
        }
        return result == found ? found : List.copyOf(result);
    }

    private boolean tryProjectedCode128(GrayU8 gray) {
        if (barStrips == null || !symbologies.contains(Symbology.CODE_128) || budget.outOfTime()) {
            return false;
        }
        var before = List.copyOf(hits.list());
        for (int i = 0; i < Math.min(3, barStrips.size()) && !budget.outOfTime(); i++) {
            var strip = barStrips.get(i);
            if (strip.width() < 96 || strip.width() > 384 || strip.height() < 16
                    || strip.height() > strip.width() || anyCovers(before, strip)) {
                continue;
            }
            var projected = new StripBands(strip.image(), gray, strip.toSource());
            Code128Fit.Found found = Code128Fit.read(projected, within());
            // A short substring can fit a piece of a longer, damaged parcel label.
            if (found != null && found.text().length() >= 10 && besideHits(found.text(), hits.list())
                    && !budget.outOfTime() && hits.add(code128Hit(strip, found, "code128-projected")) && !options.findAll()) {
                return true;
            }
        }
        return false;
    }

    private static BarcodeHit code128Hit(LinearBand.Crop strip, Code128Fit.Found found, String attempt) {
        PixelMap map = strip.toSource();
        return new BarcodeHit(
                found.text(),
                Symbology.CODE_128,
                List.of(map.toSource(found.left(), found.y()), map.toSource(found.right(), found.y())),
                Math.floorMod(strip.degrees() + (found.upsideDown() ? 180 : 0), 360),
                0.60,
                attempt,
                null,
                "",
                SymbolDetails.of(found.identifier())
        );
    }

    /**
     * A fit beside codes already read counts only with six characters or more and when it is not
     * part of one of them: there the strips also cross the codes read, and textures beside them
     * fitted two or three characters.
     */
    private static boolean besideHits(String text, List<BarcodeHit> before) {
        if (text.length() < 6) {
            return false;
        }
        for (BarcodeHit hit : before) {
            if (hit.text().contains(text)) {
                return false;
            }
        }
        return true;
    }

    /**
     * EAN-13 and UPC-A with modules of about a pixel, fitted on the strips of {@link BarStrips} as
     * {@link #tryCode128Fit} fits Code 128, as the last step of a read that found nothing.
     */
    private void tryEanFit(GrayU8 gray) {
        boolean ean13 = symbologies.contains(Symbology.EAN_13);
        boolean upcA = symbologies.contains(Symbology.UPC_A);
        // Unlike Code 128 not beside other hits with findAll: on shelf photos with many EAN-13
        // the strips beside the codes already read fitted random digits.
        if (!hits.isEmpty() || !ean13 && !upcA || budget.outOfTime()) {
            return;
        }
        fanout.inOrder(eanFits(gray), () -> budget.outOfTime() || !options.findAll() && !hits.isEmpty(), this::added);
    }

    /** {@link #tryEanFit} on each of the first strips ({@link #MAX_EAN_FIT_STRIPS}), side by side. */
    private List<Callable<BarcodeHit>> eanFits(GrayU8 gray) {
        // This fit covers only the main symbol. Both scan paths use this list.
        if (options.eanAddOn() == EanAddOn.REQUIRE || noCrops(gray)) {
            return List.of();
        }
        List<LinearBand.Crop> strips = barStrips(gray);
        int limit = Math.min(strips.size(), options.findAll() ? MAX_EAN_FIT_STRIPS_ALL : MAX_EAN_FIT_STRIPS);
        List<Callable<BarcodeHit>> fits = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            int index = i;
            fits.add(() -> eanFitHit(strips.get(index), EanFit.read(stripBands(index), within())));
        }
        return fits;
    }

    /** {@code found} on {@code strip} as an EAN-13 or a UPC-A asked for, or null. */
    private BarcodeHit eanFitHit(LinearBand.Crop strip, EanFit.Found found) {
        if (found == null) {
            return null;
        }
        Symbology symbology = Symbology.EAN_13;
        String text = found.text();
        if (text.charAt(0) == '0' && symbologies.contains(Symbology.UPC_A)) {
            symbology = Symbology.UPC_A;
            text = text.substring(1);
        } else if (!symbologies.contains(Symbology.EAN_13)) {
            return null;
        }
        PixelMap map = strip.toSource();
        return new BarcodeHit(
                text,
                symbology,
                List.of(map.toSource(found.left(), found.y()), map.toSource(found.right(), found.y())),
                Math.floorMod(strip.degrees() + (found.upsideDown() ? 180 : 0), 360),
                0.60,
                "ean-fit"
        );
    }

    /**
     * Whether {@link BarSegments} found no crop on the frame: the fits and the EAN halves then do
     * not run. Every one of the 448 snapshot photos these steps read in fast mode had a crop, and of
     * KAIST's 788 photos without a barcode 300 have none. Not with the postal codes, which the
     * segment voting does not find.
     */
    private boolean noCrops(GrayU8 gray) {
        return !postal() && segments(gray, options.findAll() ? 16 : 8).isEmpty();
    }

    private List<LinearBand.Crop> barStrips(GrayU8 gray) {
        if (barStrips == null) {
            List<LinearBand.Crop> strips = BarStrips.find(gray, MAX_FIT_STRIPS, fanout);
            stripBands = new AtomicReferenceArray<>(strips.size());
            barStrips = strips;
        }
        return barStrips;
    }

    /**
     * The profiles of strip {@code index} of {@link #barStrips}, which both fits read: made, and the
     * strip sampled, by the first fit that asks, and the same for the other, even side by side.
     */
    private StripBands stripBands(int index) {
        AtomicReferenceArray<StripBands> all = stripBands;
        StripBands bands = all.get(index);
        if (bands == null) {
            StripBands made = new StripBands(barStrips.get(index).image());
            bands = all.compareAndSet(index, null, made) ? made : all.get(index);
        }
        return bands;
    }

    /** How far, as a share of its length, a band read may lie from a read code's line to be that code. */
    private static final double ON_LINE = 0.1;

    /**
     * Whether the middle of a linear band read lies on the scan line of a linear code already read
     * with other content: a second, wrong decode of that same symbol from a crop across it.
     */
    private boolean onReadLine(BarcodeHit hit) {
        if (hit.symbology().twoDimensional() || hit.corners().isEmpty()) {
            return false;
        }
        double cx = 0;
        double cy = 0;
        for (ImagePoint point : hit.corners()) {
            cx += point.x();
            cy += point.y();
        }
        cx /= hit.corners().size();
        cy /= hit.corners().size();
        for (BarcodeHit other : hits.list()) {
            List<ImagePoint> line = other.corners();
            if (other.symbology().twoDimensional() || line.size() < 2 || other.text().equals(hit.text())) {
                continue;
            }
            ImagePoint p = line.get(0);
            ImagePoint q = line.size() > 2 ? line.get(line.size() / 2) : line.get(1);
            double dx = q.x() - p.x();
            double dy = q.y() - p.y();
            double length2 = dx * dx + dy * dy;
            if (length2 < 1) {
                continue;
            }
            double u = Math.max(0, Math.min(1, ((cx - p.x()) * dx + (cy - p.y()) * dy) / length2));
            double ex = cx - p.x() - u * dx;
            double ey = cy - p.y() - u * dy;
            if (ex * ex + ey * ey < ON_LINE * ON_LINE * length2) {
                return true;
            }
        }
        return false;
    }

    private boolean sameRightHalf(BarcodeHit hit) {
        if (hit.symbology() != Symbology.EAN_13 && hit.symbology() != Symbology.UPC_A) {
            return false;
        }
        String right = hit.text().substring(hit.text().length() - 6);
        for (BarcodeHit other : hits.list()) {
            if ((other.symbology() == Symbology.EAN_13 || other.symbology() == Symbology.UPC_A)
                    && !other.text().equals(hit.text()) && other.text().endsWith(right)) {
                return true;
            }
        }
        return false;
    }

    /**
     * EAN-13 and UPC-A in blurred crops of {@link BarSegments}, read on the three sharpened copies
     * of {@link Deblur} when nothing else was read, late in both modes. A text counts when no copy
     * of the crop reads another one, no other text reads on any row of a copy that read it, and either all three
     * copies read it or it is confirmed: by {@link EanFit} on the crop or a copy, by two copies,
     * or on four rows of one. A copy alone also reads a left half that its ghost turned into other
     * digits, beside the right half of the real code. Like the fits after it, this takes no
     * attempt slot: only the time budget stops it, as the crops before it often spend the attempts.
     */
    private void tryDeblurredBands(GrayU8 gray) {
        if (!hits.isEmpty()) {
            return;
        }
        fanout.inOrder(deblurredCrops(gray), () -> budget.outOfTime() || !hits.isEmpty(), this::added);
    }

    /** {@link #tryDeblurredBands} on each crop of {@link #bandCrops}, side by side; none without EAN-13 and UPC-A or without crops of {@link BarSegments}. */
    private List<Callable<BarcodeHit>> deblurredCrops(GrayU8 gray) {
        Set<Symbology> retail = EnumSet.noneOf(Symbology.class);
        for (Symbology symbology : new Symbology[]{Symbology.EAN_13, Symbology.UPC_A}) {
            if (symbologies.contains(symbology)) {
                retail.add(symbology);
            }
        }
        List<Callable<BarcodeHit>> crops = new ArrayList<>();
        if (!retail.isEmpty() && segmentCrops) {
            for (LinearBand.Crop crop : bandCrops) {
                crops.add(() -> deblurred(crop, retail, gray));
            }
        }
        return crops;
    }

    /** What {@link #tryDeblurredBands} reads on {@code crop}, or null. */
    private BarcodeHit deblurred(LinearBand.Crop crop, Set<Symbology> retail, GrayU8 gray) {
        Deblur deblur = Deblur.blurred(crop);
        if (deblur == null) {
            return null;
        }
        String[] names = {"linear-band-deghost", "linear-band-deghost-back", "linear-band-defocus"};
        // Side by side the three copies are built and read at once, and taken in this order.
        Consumer<List<Runnable>> within = within();
        GrayU8[] copies = within == null ? deblur.variants() : deblur.variants(within);
        @SuppressWarnings("unchecked")
        List<BarcodeHit>[] reads = new List[copies.length];
        if (within != null) {
            List<Runnable> reading = new ArrayList<>(copies.length);
            for (int i = 0; i < copies.length; i++) {
                int index = i;
                reading.add(() -> reads[index] = BitmapDecoder.read(copies[index], deblur.toSource(), names[index], deblur.degrees(), 0.60,
                        retail, false, false, options.eanAddOn()));
            }
            within.accept(reading);
        }
        BarcodeHit first = null;
        String key = null;
        int reading = 0;
        int own = 0;
        int rival = 0;
        boolean conflict = false;
        for (int i = 0; i < copies.length && !conflict; i++) {
            List<BarcodeHit> read = reads[i] != null ? reads[i] : BitmapDecoder.read(copies[i], deblur.toSource(), names[i], deblur.degrees(), 0.60,
                    retail, false, false, options.eanAddOn());
            if (read.isEmpty()) {
                continue;
            }
            BarcodeHit hit = read.get(0);
            String text = BitmapDecoder.eanSupportKey(hit.text());
            if (first == null) {
                first = hit;
                key = text;
            } else if (!text.equals(key)) {
                conflict = true;
                continue;
            }
            reading++;
            for (var entry : BitmapDecoder.eanRowSupport(copies[i]).entrySet()) {
                if (entry.getKey().equals(key)) {
                    own = Math.max(own, entry.getValue());
                } else {
                    rival = Math.max(rival, entry.getValue());
                }
            }
        }
        // The rows read the copies of the strongest box only, as tapirscan deblurs one box a frame: on a frame without a symbol they cost the most.
        if (first == null && !conflict) {
            return crop == bandCrops.get(0) ? deblurredRows(deblur, copies, names, retail, gray) : null;
        }
        if (conflict) {
            return null;
        }
        if (reading == copies.length || rival == 0 && (reading >= 2 || own >= 4 || fitted(deblur, copies, key, within))) {
            return first;
        }
        return null;
    }

    /**
     * What the rows of {@link RetailEngine} read on the sharpened copies of a crop whose own rows
     * read nothing there, as tapirscan reads its deblurred crops ({@code recover_deblurred_crops}
     * of {@code bindings/rust/src/pipeline/deblur.rs}): a text on four rows of a copy. A copy is
     * a restored image, and its rows can agree on a wrong text as clearly as on a right one, so
     * beyond tapirscan the text counts only when the pixels of the frame follow its modules, when
     * no lines of the frame across it read another text, and when no copy reads another text on
     * four rows. The rows read no supplement.
     */
    private BarcodeHit deblurredRows(Deblur deblur, GrayU8[] copies, String[] names, Set<Symbology> retail, GrayU8 gray) {
        if (options.eanAddOn() != EanAddOn.IGNORE) {
            return null;
        }
        String text = null;
        BarcodeHit hit = null;
        for (int i = 0; i < copies.length; i++) {
            double w = copies[i].width - 1;
            double h = copies[i].height - 1;
            for (RetailEngine.Found found : RetailEngine.read(copies[i], List.of(new ProfileLines.Quad(0, 0, w, 0, w, h, 0, h)))) {
                if (found.support() < 4) {
                    continue;
                }
                if (text != null && !text.equals(found.text())) {
                    return null;
                }
                text = found.text();
                double[] polygon = new double[8];
                for (int k = 0; k < 8; k += 2) {
                    ImagePoint point = deblur.toSource().toSource(found.polygon()[k], found.polygon()[k + 1]);
                    polygon[k] = point.x();
                    polygon[k + 1] = point.y();
                }
                boolean upcA = text.charAt(0) == '0' && retail.contains(Symbology.UPC_A);
                if (hit != null || !upcA && !retail.contains(Symbology.EAN_13)
                        || !SourceCheck.agrees(gray, polygon, text) || SourceCheck.contradicted(gray, polygon, text)) {
                    continue;
                }
                ImagePoint left = new ImagePoint((polygon[0] + polygon[6]) / 2, (polygon[1] + polygon[7]) / 2);
                ImagePoint right = new ImagePoint((polygon[2] + polygon[4]) / 2, (polygon[3] + polygon[5]) / 2);
                if (Math.hypot(right.x() - left.x(), right.y() - left.y()) < 30) {
                    continue;
                }
                int degrees = !found.upsideDown() && deblur.degrees() == 0 ? -1 : Math.floorMod(deblur.degrees() + (found.upsideDown() ? 180 : 0), 360);
                hit = new BarcodeHit(upcA ? text.substring(1) : text, upcA ? Symbology.UPC_A : Symbology.EAN_13, List.of(left, right), degrees, 0.60,
                        names[i] + "-rows");
            }
        }
        return hit;
    }

    /**
     * EAN-13 and UPC-A joined from halves on different rows by {@link EanHalves}, on the image, its
     * halved frame and the image turned by 90 degrees, at whole and at quarter pixels, when fast
     * mode read nothing else, after the fits: with findAll a fit beside it would not run. On the
     * snapshot images fast mode missed it read 63 more and no wrong text. Like the fits it takes no
     * attempt slot.
     */
    private void tryEanHalves(GrayU8 gray) {
        boolean ean13 = symbologies.contains(Symbology.EAN_13);
        boolean upcA = symbologies.contains(Symbology.UPC_A);
        // Halves read no supplement, so they cannot give a symbol that has to carry one.
        if (!hits.isEmpty() || !ean13 && !upcA || options.eanAddOn() == EanAddOn.REQUIRE || budget.outOfTime()) {
            return;
        }
        fanout.inOrder(halves(gray), () -> budget.outOfTime() || !hits.isEmpty(), this::added);
    }

    /**
     * {@link #tryEanHalves} on the frame, its halved copy and the frame turned by 90 degrees, side
     * by side, each at whole and then at quarter pixels.
     */
    private List<Callable<BarcodeHit>> halves(GrayU8 gray) {
        if (noCrops(gray)) {
            return List.of();
        }
        linearRegions(gray);
        List<java.util.function.Supplier<Transformed>> sources = new ArrayList<>();
        sources.add(() -> Geometry.rotateOrthogonal(gray, 0));
        if (Math.min(gray.width, gray.height) >= 800) {
            sources.add(() -> Geometry.boxDownscaled(gray, 2));
        }
        sources.add(() -> Geometry.rotateOrthogonal(gray, 90,
                filledRows(EnumSet.of(Symbology.EAN_13), Geometry.orthogonalMap(gray.width, gray.height, 90), gray, 90)));
        List<Callable<BarcodeHit>> reads = new ArrayList<>(sources.size());
        for (java.util.function.Supplier<Transformed> made : sources) {
            reads.add(() -> {
                Transformed source = made.get();
                BinaryBitmap bitmap = BinaryBitmap.hybrid(new GrayLuminanceSource(source.image()))
                        .restrictRows(linearRows(source.image().width, source.image().height, source.toSource()));
                BarcodeHit hit = rowHit(source, EanHalves.read(bitmap, 1), "ean-halves");
                return hit != null || budget.outOfTime() ? hit : rowHit(source, EanHalves.read(bitmap, 4), "ean-halves");
            });
        }
        return reads;
    }

    /** {@code found} on {@code source} as an EAN-13 or a UPC-A asked for, or null. */
    private BarcodeHit rowHit(Transformed source, EanHalves.Found found, String attempt) {
        if (found == null) {
            return null;
        }
        // A late fit can read a format that shown() removed from the other searches.
        Set<Symbology> formats = options.symbologies();
        Symbology symbology = Symbology.EAN_13;
        String text = found.text();
        if (text.charAt(0) == '0' && formats.contains(Symbology.UPC_A)) {
            symbology = Symbology.UPC_A;
            text = text.substring(1);
        } else if (!formats.contains(Symbology.EAN_13)) {
            return null;
        }
        PixelMap map = source.toSource();
        return new BarcodeHit(
                text,
                symbology,
                List.of(map.toSource(found.left(), found.row()), map.toSource(found.right(), found.row())),
                Math.floorMod(sourceAngle(source) + (found.upsideDown() ? 180 : 0), 360),
                0.60,
                attempt
        );
    }

    /**
     * Luma turns a red background into a dark gray under black bars, and blue bars into a middling
     * gray on white. The brightest channel of each pixel keeps the first contrast, the darkest the
     * second. Fast mode reads both, with the formats of the variants, when nothing else read a colour
     * image, as its very last step: earlier, a short Code 128 on a parcel read there before the
     * band crops and the fits reached the labelled one. No attempt slot.
     */
    private void tryColourChannels() {
        if (!hits.isEmpty() || budget.outOfTime()) {
            return;
        }
        fanout.inOrder(channelReads(), () -> budget.outOfTime() || !options.findAll() && !hits.isEmpty(), this::accept);
    }

    /** {@link #tryColourChannels} on the brightest and on the darkest channel, side by side; none for a gray image. */
    private List<Callable<List<BarcodeHit>>> channelReads() {
        BufferedImage image = colour;
        Set<Symbology> formats = gated(variantFormats());
        if (image == null || formats.isEmpty()) {
            return List.of();
        }
        boolean all = options.findAll();
        Once<GrayU8[]> planes = new Once<>(() -> GrayImages.channels(image));
        List<Callable<List<BarcodeHit>>> reads = new ArrayList<>(2);
        for (int plane = 0; plane < 2; plane++) {
            int index = plane;
            String attempt = plane == 0 ? "channel-max" : "channel-min";
            reads.add(() -> {
                GrayU8[] made = planes.get();
                return made == null ? List.of() : readVariant(made[index], PixelMap.IDENTITY, attempt, 0, false, formats, 0.72, all);
            });
        }
        return reads;
    }

    /**
     * Whether {@link EanFit} reads {@code key} on the resampled crop or on one of its copies; with
     * {@code within} the four fits run side by side and are taken in this order.
     */
    private static boolean fitted(Deblur deblur, GrayU8[] copies, String key, Consumer<List<Runnable>> within) {
        if (within != null) {
            GrayU8[] images = new GrayU8[copies.length + 1];
            images[0] = deblur.original();
            System.arraycopy(copies, 0, images, 1, copies.length);
            EanFit.Found[] fits = new EanFit.Found[images.length];
            List<Runnable> fitting = new ArrayList<>(images.length);
            for (int i = 0; i < images.length; i++) {
                int index = i;
                fitting.add(() -> fits[index] = EanFit.read(new StripBands(images[index]), within));
            }
            within.accept(fitting);
            for (EanFit.Found found : fits) {
                if (found != null && BitmapDecoder.eanSupportKey(found.text()).equals(key)) {
                    return true;
                }
            }
            return false;
        }
        EanFit.Found found = EanFit.read(deblur.original());
        if (found != null && BitmapDecoder.eanSupportKey(found.text()).equals(key)) {
            return true;
        }
        for (GrayU8 copy : copies) {
            found = EanFit.read(copy);
            if (found != null && BitmapDecoder.eanSupportKey(found.text()).equals(key)) {
                return true;
            }
        }
        return false;
    }

    private BarcodeHit firstRead(GrayU8 image, LinearBand.Crop crop, String attempt, Set<Symbology> formats) {
        List<BarcodeHit> read = readImage(image, crop.toSource(), attempt, crop.degrees(), true, formats, 0.64, false);
        return read == null || read.isEmpty() ? null : read.get(0);
    }

    /** Whether the top and the bottom half of {@code image} each read {@code text} on their own. */
    private boolean halvesRead(GrayU8 image, String text, Set<Symbology> formats, boolean globalBinarizer) {
        int half = image.height / 2;
        if (half < 4) {
            return false;
        }
        for (int[] box : new int[][]{{0, 0, image.width, half}, {0, half, image.width, image.height}}) {
            List<BarcodeHit> part = readImage(ContentBounds.crop(image, box), PixelMap.IDENTITY, "half", 0,
                    globalBinarizer, formats, 0.64, false);
            if (part == null || part.isEmpty() || !part.get(0).text().equals(text)) {
                return false;
            }
        }
        return true;
    }

    private boolean rescueDone(boolean all) {
        return budget.outOfTime() || !all && !hits.isEmpty();
    }

    /**
     * The reads of a crop of {@link #rescueJobs} as {@link #acceptBand} takes them, without a
     * UPC-E the frame shows bars just past: a crop that ends, or is padded white, at the middle guard
     * of an EAN-13 reads its left half as a UPC-E, as two BarBeR photos did, one of them in place of
     * its EAN-13. An EAN-8 has no such counterpart, and the real ones of the public tapirscan
     * benchmark can have the dark edge of their label or collage 5 modules past their ends.
     */
    private void acceptRescued(GrayU8 gray, List<BarcodeHit> found) {
        if (found == null) {
            return;
        }
        List<BarcodeHit> kept = new ArrayList<>(found.size());
        for (BarcodeHit hit : found) {
            if (hit.symbology() != Symbology.UPC_E || hit.corners().size() != 2 || !hit.addOn().isEmpty()) {
                kept.add(hit);
                continue;
            }
            ImagePoint a = hit.corners().get(0);
            ImagePoint b = hit.corners().get(1);
            if (QuietZone.clear(gray, a.x(), a.y(), b.x(), b.y(), 51)) {
                kept.add(hit);
            }
        }
        acceptBand(kept);
    }

    /** The reads of a band crop, without a wrong left half beside a code read ({@link #sameRightHalf}) or, with findAll, a read across one ({@link #onReadLine}). */
    private void acceptBand(List<BarcodeHit> found) {
        if (found == null) {
            return;
        }
        for (BarcodeHit hit : found) {
            if (!sameRightHalf(hit) && !(options.findAll() && onReadLine(hit))) {
                hits.add(hit);
            }
        }
    }

    private BandReader bandReader() {
        return new BandReader(this::stop, this::tryGray, this::tryBand);
    }

    private void refineMissedBands(Set<Symbology> linear) {
        if (options.findAll() || linear.isEmpty() || bandCrops.isEmpty()) {
            return;
        }
        bandReader().refine(bandCrops, linear);
        // Foto(312), Foto(760), Foto(762) and Foto(827) still miss every binarizer.
        // The sharpest rows correlate with the EAN templates. The same attempt
        // then tries a coarser grid, which is what reads Foto(751) and Foto(771).
        // This stays last: an earlier slot would push Foto(489) off the ladder.
        if (!stop()) {
            correlateRemaining();
        }
    }

    /**
     * One attempt for every wide crop still unread. The correlator does not call
     * ZXing, so the attempt is counted here. A narrow crop was not in the false-read
     * check and is skipped.
     *
     * <p>The guarded grid runs on every wide crop first. The coarser grid runs only
     * when that pass misses them all, inside the same attempt. An earlier crop must
     * not be allowed to win on the loose grid while a later crop still has a guarded
     * hit: the loose grid is what reads a smeared bar, and it is also what would
     * replace a guarded payload if it ran first.
     */
    private void correlateRemaining() {
        // The correlator reads the thirteen digits only, never a supplement.
        if (stop() || options.eanAddOn() == EanAddOn.REQUIRE
                || (!symbologies.contains(Symbology.EAN_13) && !symbologies.contains(Symbology.UPC_A))) {
            return;
        }
        boolean wide = false;
        for (LinearBand.Crop crop : bandCrops) {
            GrayU8 image = crop.image();
            if (image.width >= 280 && image.height >= 24) {
                wide = true;
                break;
            }
        }
        if (!wide) {
            return;
        }
        // Pass 2 halves the module step. It runs only after the guarded grid and the
        // coarse loose grid both miss, so it cannot replace Foto(751) or Foto(771).
        // Foto(714) is the frame that needs module 3.1.
        BarcodeHit hit = correlateCrops(0);
        if (hit == null) {
            hit = correlateCrops(1);
        }
        if (hit == null) {
            hit = correlateCrops(2);
        }
        List<Logged> log = budget.log();
        if (log != null) {
            log.add(new Logged(Logged.HIT, null, hit));
            return;
        }
        budget.count();
        if (hit != null) {
            hits.add(hit);
        }
    }

    /** The first crop this grid reads, as a hit, or null. 0 guarded, 1 coarse, 2 medium module step. */
    private BarcodeHit correlateCrops(int pass) {
        for (LinearBand.Crop crop : bandCrops) {
            EanCorrelator.Found found = switch (pass) {
                case 0 -> EanCorrelator.read(crop.image());
                case 1 -> EanCorrelator.readLoose(crop.image());
                default -> EanCorrelator.readMedium(crop.image());
            };
            if (found == null) {
                continue;
            }
            String text = found.text();
            Symbology symbology = Symbology.EAN_13;
            if (text.charAt(0) == '0' && symbologies.contains(Symbology.UPC_A)) {
                symbology = Symbology.UPC_A;
                text = text.substring(1);
            } else if (!symbologies.contains(Symbology.EAN_13)) {
                continue;
            }
            int rotation = crop.degrees();
            int orientation = !found.upsideDown() && rotation == 0
                    ? -1
                    : Math.floorMod((found.upsideDown() ? 180 : 0) + rotation, 360);
            GrayU8 image = crop.image();
            PixelMap map = crop.toSource();
            int mid = image.height / 2;
            return new BarcodeHit(
                    text,
                    symbology,
                    List.of(map.toSource(0, mid), map.toSource(image.width - 1, mid)),
                    orientation,
                    0.70,
                    "ean-correlate"
            );
        }
        return null;
    }

    private Set<Symbology> linearFormats() {
        EnumSet<Symbology> formats = EnumSet.noneOf(Symbology.class);
        for (Symbology symbology : symbologies) {
            if (symbology.linear()) {
                formats.add(symbology);
            }
        }
        return formats;
    }

    /**
     * One ZXing attempt per smaller pyramid layer. Factor 3 and threshold 500 match
     * zxing-cpp {@code ReaderOptions}. Confidence stays under the angle attempts.
     * The attempt name carries the integer width ratio used to map corners back.
     */
    private void tryDownscale(GrayU8 gray) {
        if (stop()) {
            return;
        }
        for (Transformed layer : Geometry.boxPyramid(gray, 500, 3)) {
            int factor = gray.width / layer.image().width;
            tryGray(layer.image(), layer.toSource(), "downscale-" + factor, 0, false, false, 0.70, false);
        }
    }

    /**
     * Overlapping tiles for a small matrix symbol on a large label.
     * A dotted clock track is rarely one quadrilateral, so the symbol is read from a
     * tile that contains it. Linear formats stay off: a tile that slices
     * a long bar code checksums as a short retail code.
     */
    private void tryTiles(GrayU8 gray) {
        if (stop() || gray.width < 240 || gray.height < 240) {
            return;
        }
        Set<Symbology> matrix = twoDimensional();
        if (matrix.isEmpty()) {
            return;
        }
        int tileWidth = Math.max(32, (int) Math.round(gray.width * 0.55));
        int tileHeight = Math.max(32, (int) Math.round(gray.height * 0.55));
        if (tileWidth >= gray.width - 8 && tileHeight >= gray.height - 8) {
            return;
        }
        int columns = 3;
        int rows = 3;
        for (int row = 0; row < rows; row++) {
            int y = row * (gray.height - tileHeight) / (rows - 1);
            for (int column = 0; column < columns; column++) {
                if (stop()) {
                    return;
                }
                int x = column * (gray.width - tileWidth) / (columns - 1);
                Transformed tile = Geometry.crop(gray, x, y, tileWidth, tileHeight);
                tryGray(tile.image(), tile.toSource(), "tile-" + column + "-" + row, 0, false, matrix, 0.70, false);
            }
        }
    }

    /**
     * The traces of {@code gray}, one attempt each, in this order: QR Code, Micro QR, Aztec and Data
     * Matrix. They sit after the cheap ladder, so a clean symbol still stops on {@code original-*},
     * and their confidence stays under those hits and under {@code inverted-luma}. They share one
     * matrix and run side by side; a trace counts while an attempt is left, as one after another.
     */
    private void runTraces(GrayU8 gray) {
        List<Callable<Runnable>> jobs = new ArrayList<>();
        Once<TraceMatrix> matrix = traceJobs(jobs, gray);
        missedOff = 0;
        fanout.inOrder(jobs, this::stop, this::take);
        keepTrace(gray, matrix);
    }

    /** The traces of {@code gray} asked for, added to {@code jobs}, and the matrix they share. */
    private Once<TraceMatrix> traceJobs(List<Callable<Runnable>> jobs, GrayU8 gray) {
        TraceMatrix cached = traced == gray ? trace : null;
        Once<TraceMatrix> matrix = new Once<>(() -> cached != null ? cached : TraceMatrix.of(gray));
        // The look at the median of the frame is for finder rings that noise broke: it runs when the
        // frame shows a ring somewhere, or when nothing has looked for one. Of the snapshot photos
        // that look read, 5 without findAll and 44 with it, all show a ring but one pathological
        // sample, which then reads from its outline; of 300 KAIST photos without a barcode 21 show one.
        boolean median = !matrixSigns.collected() || matrixSigns.qrEvidence();
        traceJob(jobs, Symbology.QR_CODE, () -> MatrixReader.qrTrace(gray, matrix.get(), within(), median));
        traceJob(jobs, Symbology.MICRO_QR, () -> MatrixReader.microQrTrace(matrix.get()));
        traceJob(jobs, Symbology.AZTEC, () -> MatrixReader.aztecTrace(matrix.get()));
        traceJob(jobs, Symbology.DATA_MATRIX, () -> MatrixReader.dataMatrixTrace(matrix.get(), within()));
        // Scratches and noise that break a finder ring of a large symbol are gone on the halved frame.
        if (Math.min(gray.width, gray.height) >= HALVED_TRACE && unreadQrRing()) {
            traceJob(jobs, Symbology.QR_CODE, () -> MatrixReader.halvedQrTrace(gray));
        }
        return matrix;
    }

    /** The least shorter side of a frame whose QR codes are traced on the halved frame as well. */
    private static final int HALVED_TRACE = 400;

    /** Whether {@link #matrixEvidence} saw a QR finder ring that lies under no read. */
    private boolean unreadQrRing() {
        return hits.isEmpty() ? matrixSigns.qrEvidence() : unread(matrixSigns.qrRings());
    }

    /** Whether one of {@code signs} lies under no read. */
    private boolean unread(List<Ring> signs) {
        List<BarcodeHit> read = hits.list();
        for (Ring ring : signs) {
            if (!signRead(read, ring.x(), ring.y())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The QR codes whose finders show and whose modules no black matrix gave right, read from the gray ({@link QrFit}).
     * It takes no attempt, and once something is read it runs only while a finder ring lies under no read.
     */
    private void tryQrFit(GrayU8 gray) {
        if (!symbologies.contains(Symbology.QR_CODE) || budget.outOfTime()
                || !hits.isEmpty() && !(options.findAll() && matrixSigns.collected() && unreadQrRing())) {
            return;
        }
        accept(MatrixReader.qrFit(gray, trace(gray), hits.list(), options.findAll()));
    }

    /**
     * The Aztec Codes whose bullseye shows and whose modules no black matrix gave right, read from the gray
     * ({@link AztecFit}). It takes no attempt, and once something is read it runs only while a bullseye lies under no read.
     */
    private void tryAztecFit(GrayU8 gray) {
        if (!symbologies.contains(Symbology.AZTEC) || budget.outOfTime()
                || !hits.isEmpty() && !(options.findAll() && matrixSigns.collected() && unread(matrixSigns.aztecRings()))) {
            return;
        }
        accept(MatrixReader.aztecFit(gray, trace(gray), hits.list(), options.findAll()));
    }

    /**
     * The Data Matrix symbols outside those read that the edge trace gave none of, read from the gray
     * ({@link DmFit}). It takes no attempt. On a frame it comes last of the steps of fast mode and
     * only when they read nothing: most frames without a read at that point show no Data Matrix.
     */
    private void tryDmFit(GrayU8 gray) {
        if (symbologies.contains(Symbology.DATA_MATRIX) && !budget.outOfTime()) {
            accept(MatrixReader.dmFit(gray, hits.list(), options.findAll()));
        }
    }

    /** A trace of {@code symbology}, when asked for, that counts only while an attempt is left, as one. */
    private void traceJob(List<Callable<Runnable>> jobs, Symbology symbology, Callable<List<BarcodeHit>> read) {
        if (!symbologies.contains(symbology)) {
            return;
        }
        jobs.add(() -> {
            List<BarcodeHit> found = (missedOff & OFF_TRACES) != 0 ? null : read.call();
            return () -> {
                if (!stop()) {
                    budget.count();
                    accept(found);
                }
            };
        });
    }

    /** The matrix of {@code gray}'s traces, if one of them built it, kept for the next trace of {@code gray}. */
    private void keepTrace(GrayU8 gray, Once<TraceMatrix> matrix) {
        TraceMatrix made = matrix.made();
        if (made != null && traced != gray) {
            trace = made;
            traced = gray;
        }
    }

    /** One result of the jobs of {@link #runTraces} or {@link #readMissed}, taken in order on the calling thread. */
    private void take(Runnable result) {
        result.run();
        missedOff |= stop() ? OFF_TRACES : 0;
    }

    private void locate(GrayU8 gray) {
        if (stop()) {
            return;
        }
        localizer.localize(gray, PixelMap.IDENTITY, symbologies, new RegionLocalizer.Sink() {
            @Override
            public boolean open() {
                return !stop();
            }

            @Override
            public void decoded(BarcodeHit hit) {
                if (stop()) {
                    return;
                }
                List<Logged> log = budget.log();
                if (log != null) {
                    log.add(new Logged(Logged.HIT, null, hit));
                    return;
                }
                budget.count();
                hits.add(hit);
            }

            @Override
            public void candidate(
                    GrayU8 luma,
                    PixelMap toSource,
                    List<ImagePoint> corners,
                    String attempt,
                    Set<Symbology> formats
            ) {
                tryGray(luma, toSource, attempt, 0, false, formats, 0.76, false);
            }
        });
    }

    /**
     * The slots of the frames the variants of {@link #ladder} build once and read again turned: the
     * illumination, the mean and the Otsu threshold, as bits, the halved frame and the stretched frame.
     */
    private static final int BUILT = 5;
    private static final int STRETCHED = 4;

    /** The image in {@code slot}, built by {@code make} if no job built it, and the slot emptied: its last reader takes it. */
    @SuppressWarnings("unchecked")
    private static <T> T taken(AtomicReferenceArray<Object> slots, int slot, java.util.function.Supplier<T> make) {
        Object image = slots.getAndSet(slot, null);
        return image == null ? make.get() : (T) image;
    }

    /**
     * The image in {@code slot}, built by {@code make} the first time it is asked for. Two jobs
     * asking at once may both build it; either copy is the same image.
     */
    @SuppressWarnings("unchecked")
    private static <T> T built(AtomicReferenceArray<Object> slots, int slot, java.util.function.Supplier<T> make) {
        Object image = slots.get(slot);
        if (image == null) {
            image = make.get();
            slots.compareAndSet(slot, null, image);
        }
        return (T) image;
    }

    // Geometry turns the image clockwise. A row read left to right on that
    // image points in the opposite rotation when mapped back to the source.
    private static int sourceAngle(Transformed turned) {
        return Math.floorMod(-turned.degrees(), 360);
    }

    /** {@code image} turned by 90 degrees and read, its corners mapped back through {@code toSource}. */
    private List<BarcodeHit> readTurned(GrayU8 image, PixelMap toSource, String attempt, boolean global,
            Set<Symbology> formats, double confidence, boolean multi) {
        Transformed turned = Geometry.rotateOrthogonal(image, 90,
                filledRows(formats, Geometry.orthogonalMap(image.width, image.height, 90).before(toSource), image, 90));
        return readVariant(turned.image(), turned.toSource().before(toSource), attempt, sourceAngle(turned), global, formats, confidence, multi);
    }

    /**
     * One decode that does not touch the attempt counter. {@code null} means the image is
     * too small to be an attempt, matching {@link #tryGray}.
     */
    private List<BarcodeHit> readImage(
            GrayU8 image,
            PixelMap toSource,
            String attempt,
            int degrees,
            boolean globalBinarizer,
            Set<Symbology> formats,
            double confidence,
            boolean multi
    ) {
        if (image.width < 2 || image.height < 2) {
            return null;
        }
        if (formats.isEmpty()) {
            return List.of();
        }
        return BitmapDecoder.read(image, toSource, attempt, degrees, confidence, formats, globalBinarizer, multi, options.eanAddOn());
    }

    /**
     * Whether a read of the candidates first counts before the variants of the whole frame. A
     * crop is read on its own pixels, without the rows around it: read before the variants, on
     * the snapshot photos crops returned a wrong EAN-13 or UPC-A on 6 photos a variant read right,
     * 5 of them with a wrong left half, and a UPC-E cut from an EAN-13 on 2. An EAN-13 or UPC-A
     * counts only when one of the lines of the frame beside it repeats it ({@link EanCrossCheck}):
     * 5 of those 6 had none, and of a quarter of the photos a variant read the same, 549 of 643
     * had one. A UPC-E always waits.
     */
    private static boolean confirmedEarly(BarcodeHit hit, GrayU8 gray) {
        // A read of the lines across a box counts at once when three lines of the frame's own
        // pixels agree on it; one on two lines only ({@link LineReader#PAIR}) is checked as a crop's read is.
        if (hit.attempt().startsWith("scan-line") && !hit.attempt().equals(LineReader.PAIR) || hit.attempt().equals(LineReader.ROWS) || hit.attempt().equals(LineReader.E_ROWS)) {
            return true;
        }
        if (hit.symbology() == Symbology.UPC_E) {
            return false;
        }
        if ((hit.symbology() == Symbology.EAN_13 || hit.symbology() == Symbology.UPC_A) && hit.corners().size() == 2) {
            ImagePoint a = hit.corners().get(0);
            ImagePoint b = hit.corners().get(1);
            return EanCrossCheck.repeated(gray, a.x(), a.y(), b.x(), b.y(), hit.text());
        }
        return true;
    }

    /**
     * The patches of {@link BarStrips}, then the crops of {@link BarSegments} and their rescue,
     * each read a job of its own: a parallel reader runs them side by side, and every read is
     * taken here in this order with the checks it had when they ran one after another, so the hits
     * are the same. A job no longer counted does not run ({@link #candidatesOff}).
     * <ul>
     * <li>The patches of parallel bars of {@link BarStrips}, sampled at the angle of their own
     * gradients. The band search tries a few angles and ranks bands of edges, so a symbol between
     * its angles, or beside a block of printed text, is cut badly or not at all.</li>
     * <li>Each crop as it is and stretched, an attempt each, then on an image nothing has read the
     * first eight thresholded by Otsu and by the local mean, for the longer codes: in find-all
     * mode, beside a symbol already read, the mean threshold returned 60 EAN-13 with the right half
     * of that symbol and a wrong left. With findAll the crops past the eighth are read last: read
     * first, they spent the attempts the thresholds of the first eight need on an image nothing has
     * read yet.</li>
     * <li>The rescue of the crops ({@link #rescueJobs}).</li>
     * </ul>
     */
    private void readCandidates(GrayU8 gray) {
        Set<Symbology> formats = linearFormats();
        if (formats.isEmpty() || stop()) {
            return;
        }
        // Single lines across the boxes of BarSegments, sampled from the frame, come before any crop
        // is read as an image: they cost a few milliseconds a photo and read symbols under shading
        // and low contrast, which the crops and the variants of the whole frame read after them.
        List<BarcodeHit> lines = postal() ? null : LineReader.read(gray, segments(gray, options.findAll() ? 16 : 8), LineReader.formats(formats, options.eanAddOn()),
                formats.contains(Symbology.EAN_8) && options.eanAddOn() == EanAddOn.IGNORE,
                formats.contains(Symbology.UPC_E) && options.eanAddOn() == EanAddOn.IGNORE);
        BarcodeHit pending = null;
        if (lines != null) {
            budget.count();
            if (options.findAll()) {
                // Keep the first candidate only, as in single-result mode. A
                // two-line read must never be appended to a list of other labels.
                for (int i = lines.size() - 1; i >= 0; i--) {
                    BarcodeHit line = lines.get(i);
                    if (!confirmedEarly(line, gray)) {
                        lines.remove(i);
                        if (i == 0 && options.mode() != DecodeMode.QUICK && spareLine == null
                                && (line.attempt().equals(LineReader.PAIR) || line.attempt().equals(LineReader.ROW_PAIR))
                                && (line.symbology() == Symbology.EAN_13 || line.symbology() == Symbology.UPC_A)) {
                            spareLine = line;
                        }
                    }
                }
                acceptBand(lines);
                if (allowSheet && !hits.isEmpty()) {
                    readSheet(gray, hits.list());
                }
            } else if (!lines.isEmpty()) {
                // Without findAll a read returns one symbol: the first of the strongest box. One
                // that the frame does not confirm waits for the crops, and counts when they read nothing.
                if (confirmedEarly(lines.get(0), gray)) {
                    acceptBand(lines.subList(0, 1));
                } else {
                    pending = lines.get(0);
                }
            }
            if (stop()) {
                return;
            }
        }
        BarcodeHit waiting = pending;
        List<LinearBand.Crop> strips = barStrips(gray);
        List<Callable<List<BarcodeHit>>> stripReads = new ArrayList<>();
        for (LinearBand.Crop strip : strips.subList(0, Math.min(MAX_READ_STRIPS, strips.size()))) {
            stripReads.add(() -> readImage(strip.image(), strip.toSource(), "bar-strip", strip.degrees(), false, formats, 0.70, false));
        }
        fanout.inOrder(stripReads, this::stop, read -> {
            if (read != null) {
                budget.count();
                accept(read);
            }
        });
        if (stop()) {
            takeWaiting(waiting);
            return;
        }
        // The bars of a postal code stand on one track of unequal height, which gives segment
        // voting no family of parallel edges of about one length; those read only when asked for.
        boolean postal = formats.contains(Symbology.ROYAL_MAIL) || formats.contains(Symbology.JAPAN_POST);
        bandCrops = postal ? LinearBand.find(gray, fanout, true) : segments(gray, options.findAll() ? 16 : 8);
        segmentCrops = !postal;
        List<LinearBand.Crop> crops = bandCrops;
        int first = postal ? crops.size() : Math.min(8, crops.size());
        Set<Symbology> longer = EnumSet.copyOf(formats);
        longer.retainAll(EnumSet.of(Symbology.EAN_13, Symbology.UPC_A, Symbology.CODE_128, Symbology.CODE_39));
        Set<Symbology> shorter = EnumSet.copyOf(formats);
        shorter.retainAll(EnumSet.of(Symbology.EAN_8, Symbology.UPC_E));

        List<Callable<Candidate>> jobs = new ArrayList<>();
        cropJobs(jobs, crops.subList(0, first), formats);
        jobs.add(() -> new Candidate(Take.THRESHOLDS, null));
        if (!longer.isEmpty()) {
            for (LinearBand.Crop crop : crops.subList(0, first)) {
                jobs.add(thresholdJob(crop, longer, true));
                jobs.add(thresholdJob(crop, longer, false));
            }
        }
        cropJobs(jobs, crops.subList(first, crops.size()), formats);
        if (segmentCrops) {
            rescueJobs(jobs, gray, crops, formats, shorter);
        }
        boolean all = options.findAll();
        boolean[] thresholds = new boolean[2];
        // With findAll the variants have often read something already: the thresholds are off from the start.
        candidatesOff = candidatesOff(thresholds, longer, all);
        readSoFar = all ? covering(hits.list(), gray) : List.of();
        int[] taken = {0};
        fanout.inOrder(jobs, () -> rescueDone(all), job -> {
            Candidate candidate = settled(job, jobs.get(taken[0]++));
            List<BarcodeHit> read = candidate.read();
            switch (candidate.take()) {
                case CROP -> {
                    if (!stop() && read != null) {
                        budget.count();
                        acceptBand(read);
                    }
                }
                case THRESHOLDS -> {
                    thresholds[0] = true;
                    thresholds[1] = !longer.isEmpty() && hits.isEmpty();
                }
                case THRESHOLD -> {
                    if (thresholds[1] && !stop() && read != null) {
                        budget.count();
                        accept(read);
                    }
                }
                case RESCUE -> acceptRescued(gray, read);
                case SHORT -> {
                    if (hits.isEmpty() && !budget.outOfTime()) {
                        acceptRescued(gray, read);
                    }
                }
            }
            candidatesOff = candidatesOff(thresholds, longer, all);
            if (all && read != null) {
                readSoFar = covering(hits.list(), gray);
            }
        });
        takeWaiting(waiting);
    }

    /** The read of the lines that waited for the crops ({@link #readCandidates}), when they read nothing. */
    private void takeWaiting(BarcodeHit waiting) {
        if (waiting != null && hits.isEmpty()) {
            acceptBand(List.of(waiting));
        }
    }

    /**
     * What the jobs of {@link #readCandidates} can skip now: the crops and the thresholds once no
     * attempt is left, the thresholds also once anything is read, as they count only on an image
     * nothing has read when they start, the rescue once it is over, and the short codes once
     * anything is read.
     */
    private int candidatesOff(boolean[] thresholds, Set<Symbology> longer, boolean all) {
        boolean noThresholds = thresholds[0] ? !thresholds[1] : longer.isEmpty() || !hits.isEmpty();
        return (stop() ? OFF_ATTEMPTS : 0) | (noThresholds ? OFF_THRESHOLDS : 0)
                | (rescueDone(all) ? OFF_RESCUE : 0) | (!hits.isEmpty() || budget.outOfTime() ? OFF_SHORT : 0);
    }

    /** The jobs of {@link #readCandidates} that can no longer count, which then do not run. */
    private volatile int candidatesOff;
    private static final int OFF_ATTEMPTS = 1;
    private static final int OFF_THRESHOLDS = 2;
    private static final int OFF_RESCUE = 4;
    private static final int OFF_SHORT = 8;

    /** How {@link #readCandidates} takes a read. */
    private enum Take {
        /** A crop, an attempt, without a read across a code already read ({@link #acceptBand}). */
        CROP,
        /** Where the thresholds start: they run only on an image nothing has read. */
        THRESHOLDS,
        /** A threshold of a crop for the longer codes, an attempt. */
        THRESHOLD,
        /** A rescue of a crop, without an attempt ({@link #acceptRescued}). */
        RESCUE,
        /** A short code thresholded on its crop, without an attempt, on an image nothing has read. */
        SHORT
    }

    /**
     * A read of {@link #readCandidates}, null when there was nothing to read or it did not run. A read
     * of a crop names it, and one that did not run as a read covered the crop ({@link #coveredSoFar})
     * says so: {@link #settled} runs it again if the read is no longer covered when it is taken.
     */
    private record Candidate(Take take, List<BarcodeHit> read, LinearBand.Crop crop, boolean covered) {
        Candidate(Take take, List<BarcodeHit> read) {
            this(take, read, null, false);
        }

        Candidate(Take take, List<BarcodeHit> read, LinearBand.Crop crop) {
            this(take, read, crop, false);
        }

        /** A read of {@code crop} left out as a read covered it; with findAll its symbol is read already. */
        static Candidate coveredBy(Take take, LinearBand.Crop crop) {
            return new Candidate(take, null, crop, true);
        }
    }

    /**
     * {@code candidate}, which {@code job} gave, as the calling thread takes it after the reads taken
     * before it in order: a read of a crop they cover counts for nothing, and a read left out as
     * covered runs now if they no longer cover it. On a pool a job looks at the reads taken so far
     * while the calling thread may still be taking earlier ones; deciding here again gives each read
     * of a frame the hits of a read on one thread.
     */
    private Candidate settled(Candidate candidate, Callable<Candidate> job) {
        if (candidate.crop() == null || readSoFar.isEmpty() && !candidate.covered()) {
            return candidate;
        }
        if (coveredSoFar(candidate.crop())) {
            return new Candidate(candidate.take(), null);
        }
        return candidate.covered() ? Fanout.call(job) : candidate;
    }

    /**
     * The reads of {@link #hits}, as {@link #covering} counts them, when the last read of a candidate
     * was taken: with findAll a crop that one of them covers is neither read nor rescued.
     */
    private volatile List<BarcodeHit> readSoFar = List.of();

    /**
     * Whether a read of {@link #readSoFar} covers {@code crop} ({@link #covers}). A UPC-E or an EAN-8
     * covers it only when three rows of the retail engine or more read it: a short code has few
     * digits to check, and one read wrong across the bars of a crop kept the rescue from the read that
     * would have displaced it.
     */
    private boolean coveredSoFar(LinearBand.Crop crop) {
        List<BarcodeHit> read = readSoFar;
        if (read.isEmpty()) {
            return false;
        }
        double[] quad = null;
        for (BarcodeHit hit : read) {
            if ((hit.symbology() == Symbology.UPC_E || hit.symbology() == Symbology.EAN_8)
                    && !hit.attempt().equals(LineReader.SHORT_ROWS) && !hit.attempt().equals(LineReader.E_ROWS)) {
                continue;
            }
            if (quad == null) {
                quad = quad(crop);
            }
            if (covers(hit, quad)) {
                return true;
            }
        }
        return false;
    }

    /** Each crop as it is and stretched. */
    private void cropJobs(List<Callable<Candidate>> jobs, List<LinearBand.Crop> crops, Set<Symbology> formats) {
        for (LinearBand.Crop crop : crops) {
            jobs.add(() -> coveredSoFar(crop) ? Candidate.coveredBy(Take.CROP, crop)
                    : new Candidate(Take.CROP, (candidatesOff & OFF_ATTEMPTS) != 0 ? null
                    : readImage(crop.image(), crop.toSource(), "linear-band", crop.degrees(), false, formats, 0.70, false), crop));
            jobs.add(() -> {
                if (coveredSoFar(crop)) {
                    return Candidate.coveredBy(Take.CROP, crop);
                }
                if ((candidatesOff & OFF_ATTEMPTS) != 0) {
                    return new Candidate(Take.CROP, null, crop);
                }
                GrayU8 stretched = GrayImages.stretch(crop.image());
                return new Candidate(Take.CROP, stretched == crop.image() ? null
                        : readImage(stretched, crop.toSource(), "linear-band-stretch", crop.degrees(), false, formats, 0.70, false), crop);
            });
        }
    }

    /** A crop thresholded by Otsu or by the local mean, read for the longer codes. */
    private Callable<Candidate> thresholdJob(LinearBand.Crop crop, Set<Symbology> longer, boolean otsu) {
        return () -> {
            if ((candidatesOff & (OFF_ATTEMPTS | OFF_THRESHOLDS)) != 0) {
                return new Candidate(Take.THRESHOLD, null);
            }
            GrayU8 binary = GrayImages.binaryToLuma(otsu ? Thresholds.otsu(crop.image()) : Thresholds.mean(crop.image()));
            return new Candidate(Take.THRESHOLD, readImage(binary, crop.toSource(), otsu ? "linear-band-otsu" : "linear-band-mean",
                    crop.degrees(), true, longer, 0.70, false));
        };
    }

    /**
     * The crops of {@link BarSegments} read once more, five ways, each only while the budget lasts:
     * <ul>
     * <li>with a white margin: a tight crop cuts the bars at its edges, where the hybrid binarizer
     * finds no quiet zone;</li>
     * <li>turned by 90 degrees: text lines beside a symbol can join its cluster and turn the crop
     * along the text, so that the bars lie across it;</li>
     * <li>sampled again from the frame {@link #LENGTHEN} times as long: the bars a cluster takes in
     * can stop short of the guards, more often on a short code;</li>
     * <li>located again inside a large crop: a small symbol in a crop of a whole label has few
     * edges on the 768-pixel raster of the frame, and many on that of the crop;</li>
     * <li>for EAN-8 and UPC-E, thresholded by Otsu and by the local mean, as the longer codes
     * already are, and like them only on an image nothing has read.</li>
     * </ul>
     * On the rotated photos of the public tapirscan benchmark that fast mode read upright and
     * missed turned, a full read of a crop found the code on 22 of 62. A UPC-E read so counts only
     * when {@link QuietZone} finds no bar of the frame just past its ends. Like the fits these reads
     * take no attempt slot; only the time budget, or a hit without findAll, stops them.
     */
    private void rescueJobs(List<Callable<Candidate>> jobs, GrayU8 gray, List<LinearBand.Crop> crops, Set<Symbology> formats,
            Set<Symbology> shorter) {
        AtomicReferenceArray<Object> located = new AtomicReferenceArray<>(crops.size());
        for (int c = 0; c < crops.size(); c++) {
            LinearBand.Crop crop = crops.get(c);
            int slot = c;
            jobs.add(rescueJob(crop, () -> {
                Transformed padded = Geometry.pad(crop.image(), CROP_MARGIN);
                return readImage(padded.image(), padded.toSource().before(crop.toSource()), "linear-band-pad",
                        crop.degrees(), false, formats, 0.68, false);
            }));
            jobs.add(rescueJob(crop, () -> {
                Transformed turned = Geometry.rotateOrthogonal(crop.image(), 90);
                return readImage(turned.image(), turned.toSource().before(crop.toSource()), "linear-band-90",
                        (crop.degrees() + sourceAngle(turned)) % 360, false, formats, 0.66, false);
            }));
            jobs.add(rescueJob(crop, () -> lengthenedRead(gray, crop, formats, shorter)));
            if (Math.max(crop.width(), crop.height()) >= RELOCATE_SIDE) {
                for (int k = 0; k < RELOCATE_CROPS; k++) {
                    int index = k;
                    for (boolean stretch : new boolean[]{false, true}) {
                        jobs.add(rescueJob(crop, () -> innerRead(built(located, slot, () -> BarSegments.find(crop.image(), RELOCATE_CROPS)),
                                index, crop, formats, stretch)));
                    }
                }
            }
        }
        if (shorter.isEmpty()) {
            return;
        }
        for (LinearBand.Crop crop : crops) {
            jobs.add(() -> new Candidate(Take.SHORT, (candidatesOff & OFF_SHORT) != 0 ? null : shortRead(crop, shorter)));
        }
    }

    private Callable<Candidate> rescueJob(LinearBand.Crop crop, Supplier<List<BarcodeHit>> read) {
        return () -> coveredSoFar(crop) ? Candidate.coveredBy(Take.RESCUE, crop)
                : new Candidate(Take.RESCUE, (candidatesOff & OFF_RESCUE) != 0 ? null : read.get(), crop);
    }

    /**
     * The crop sampled again {@link #LENGTHEN} times as long and read. A short code read across the
     * bars of another, or of itself at a slant, can be wrong; both halves of the crop must read it.
     */
    private List<BarcodeHit> lengthenedRead(GrayU8 gray, LinearBand.Crop crop, Set<Symbology> formats, Set<Symbology> shorter) {
        LinearBand.Crop longer = BarSegments.lengthened(gray, crop, LENGTHEN);
        List<BarcodeHit> read = longer == null ? null : readImage(longer.image(), longer.toSource(),
                "linear-band-long", longer.degrees(), false, formats, 0.66, false);
        if (read == null) {
            return null;
        }
        List<BarcodeHit> kept = new ArrayList<>(read.size());
        for (BarcodeHit hit : read) {
            if (!shorter.contains(hit.symbology()) || halvesRead(longer.image(), hit.text(), EnumSet.of(hit.symbology()), false)) {
                kept.add(hit);
            }
        }
        return kept;
    }

    /** Crop {@code index} of those {@link BarSegments} located inside {@code crop}, as it is or stretched. */
    private List<BarcodeHit> innerRead(List<LinearBand.Crop> located, int index, LinearBand.Crop crop, Set<Symbology> formats,
            boolean stretch) {
        if (index >= located.size()) {
            return null;
        }
        LinearBand.Crop inner = located.get(index);
        PixelMap map = inner.toSource().before(crop.toSource());
        int degrees = (inner.degrees() + crop.degrees()) % 360;
        if (!stretch) {
            return readImage(inner.image(), map, "linear-band-inner", degrees, false, formats, 0.66, false);
        }
        GrayU8 stretched = GrayImages.stretch(inner.image());
        return stretched == inner.image() ? null
                : readImage(stretched, map, "linear-band-inner-stretch", degrees, false, formats, 0.66, false);
    }

    /**
     * A short code on the crop thresholded by Otsu and by the local mean. A short code has few
     * digits to check, and one threshold of a whole crop read wrong texts: a read counts when the
     * other threshold reads the same text, or when the top and the bottom half of its own image
     * each do.
     */
    private List<BarcodeHit> shortRead(LinearBand.Crop crop, Set<Symbology> shorter) {
        GrayU8 otsu = GrayImages.binaryToLuma(Thresholds.otsu(crop.image()));
        GrayU8 mean = GrayImages.binaryToLuma(Thresholds.mean(crop.image()));
        BarcodeHit byOtsu = firstRead(otsu, crop, "linear-band-short-otsu", shorter);
        BarcodeHit byMean = firstRead(mean, crop, "linear-band-short-mean", shorter);
        if (byOtsu != null && (byMean != null && byMean.text().equals(byOtsu.text()) || halvesRead(otsu, byOtsu.text(), shorter, true))) {
            return List.of(byOtsu);
        }
        if (byMean != null && halvesRead(mean, byMean.text(), shorter, true)) {
            return List.of(byMean);
        }
        return null;
    }

    /**
     * The traces of a frame the variants read nothing on, without findAll and after the
     * candidates, and unless a read of the candidates waits ({@link #held}) the steps after them:
     * the deblurred crops, the Code 128 and EAN fits, the EAN halves, the colour channels, and the
     * QR, Aztec and Data Matrix fits. Each
     * reads only while the steps before it read nothing, and none uses the work of another, so
     * they run side by side and their reads are taken in this order, as the steps one after
     * another took them. On a frame nothing reads they all run anyway, in less time together.
     * With a read waiting the steps after the traces would not run: it is the read.
     */
    private void readMissed(GrayU8 gray) {
        List<Callable<Runnable>> jobs = new ArrayList<>();
        Once<TraceMatrix> matrix = traceJobs(jobs, gray);
        if (held == null) {
            List<Callable<BarcodeHit>> deblurred = deblurredCrops(gray);
            if (!deblurred.isEmpty()) {
                // Deblurring needs an attempt left, as the steps before it did.
                jobs.add(() -> () -> missedOff |= stop() ? OFF_DEBLUR : 0);
                for (Callable<BarcodeHit> crop : deblurred) {
                    jobs.add(() -> {
                        BarcodeHit hit = (missedOff & OFF_DEBLUR) != 0 ? null : crop.call();
                        return () -> added((missedOff & OFF_DEBLUR) != 0 ? null : hit);
                    });
                }
            }
            List<Callable<BarcodeHit>> found = new ArrayList<>();
            if (symbologies.contains(Symbology.CODE_128)) {
                found.addAll(code128Fits(gray, List.of()));
            }
            if (symbologies.contains(Symbology.CODE_39)) {
                found.addAll(code39Fits(gray, List.of()));
            }
            if (symbologies.contains(Symbology.EAN_13) || symbologies.contains(Symbology.UPC_A)) {
                found.addAll(eanFits(gray));
                // Halves read no supplement, so they cannot give a symbol that has to carry one.
                if (options.eanAddOn() != EanAddOn.REQUIRE) {
                    found.addAll(halves(gray));
                }
            }
            for (Callable<BarcodeHit> read : found) {
                jobs.add(() -> {
                    BarcodeHit hit = read.call();
                    return () -> added(hit);
                });
            }
            for (Callable<List<BarcodeHit>> read : channelReads()) {
                jobs.add(() -> {
                    List<BarcodeHit> hit = read.call();
                    return () -> accept(hit);
                });
            }
        }
        if (symbologies.contains(Symbology.QR_CODE)) {
            jobs.add(() -> {
                List<BarcodeHit> read = MatrixReader.qrFit(gray, matrix.get(), List.of(), options.findAll());
                return () -> accept(read);
            });
        }
        if (symbologies.contains(Symbology.AZTEC)) {
            jobs.add(() -> {
                List<BarcodeHit> read = MatrixReader.aztecFit(gray, matrix.get(), List.of(), options.findAll());
                return () -> accept(read);
            });
        }
        if (whole && symbologies.contains(Symbology.DATA_MATRIX)) {
            jobs.add(() -> {
                List<BarcodeHit> read = MatrixReader.dmFit(gray, List.of(), options.findAll());
                return () -> accept(read);
            });
        }
        missedOff = 0;
        fanout.inOrder(jobs, () -> !hits.isEmpty() || budget.outOfTime(), this::take);
        keepTrace(gray, matrix);
        if (held != null && hits.isEmpty()) {
            hits = held;
        }
    }

    private void added(BarcodeHit hit) {
        if (hit != null) {
            hits.add(hit);
        }
    }

    /**
     * What the jobs of {@link #readMissed} can skip: the traces once no attempt is left, deblurring when none was.
     * Only the calling thread writes it, as it takes the results of the jobs in order; the jobs read it.
     */
    private volatile int missedOff;
    private static final int OFF_TRACES = 1;
    private static final int OFF_DEBLUR = 2;

    /**
     * The matrix the QR, Micro QR, Aztec and Data Matrix traces of {@code gray} share, built once:
     * the frame's, or late in aggressive mode its inverted copy's, which the detectors read in the
     * one polarity of the matrix.
     */
    private TraceMatrix trace(GrayU8 gray) {
        if (trace == null || traced != gray) {
            trace = TraceMatrix.of(gray);
            traced = gray;
        }
        return trace;
    }

    private void matrixEvidence(GrayU8 gray, AtomicReferenceArray<Object> built) {
        Once<BlackMatrix> wholeFrame = new Once<>(() -> {
            BinaryBitmap bitmap = BinaryBitmap.hybrid(new GrayLuminanceSource(gray));
            return (fanout.parallel() ? bitmap.sideBySide(fanout::runAll) : bitmap).getBlackMatrix();
        });
        matrixSigns = MatrixEvidence.collect(gray, options, symbologies, fanout, () -> trace(gray),
                () -> built(built, 3, () -> Geometry.boxDownscaled(gray, 2)), wholeFrame);
        if (symbologies.contains(Symbology.PDF_417)) {
            frameBlack = wholeFrame.made();
        }
    }

    /**
     * Whether a read with findAll may stop: something was read, and every box and strip the linear
     * locators found that counts ({@link #counted}), every QR finder ring and Aztec bullseye and
     * every PDF417 start or stop pattern in a region of the locators that counts ({@link #pdf417Sign})
     * lies under a read the frame confirms ({@link #covering}). Needs {@link #matrixEvidence}.
     */
    private boolean everythingRead(GrayU8 gray) {
        if (hits.isEmpty()) {
            return false;
        }
        List<BarcodeHit> read = covering(hits.list(), gray);
        if (!postal()) {
            List<LinearBand.Crop> boxes = new ArrayList<>(counted(segments(gray, 16)));
            boxes.addAll(counted(barStrips(gray)));
            for (LinearBand.Crop box : boxes) {
                if (!anyCovers(read, box)) {
                    return false;
                }
            }
        }
        return matrixSignsRead(read);
    }

    /**
     * The Data Matrix trace of a read that {@link #everythingRead} ends before the traces. A Data Matrix
     * shows the locators no sign, so the rule cannot ask for one: beside an EAN-13 or a Code 128 already
     * read, a blurred or faint one was not looked for. Of 600 synthetic frames with such a symbol beside
     * a sharp linear one fast mode with findAll read 331 before the rule, 274 without this look and 307
     * with it, for one to two percent more CPU time on our sets, whose photos hardly label such symbols.
     * Beside a PDF417 that {@link #tryPdf417Fit} read, as on excise stamps, which carry both, it looks on the
     * halved frame too, where the variants read a coarse one before.
     */
    private void lookForDataMatrix(GrayU8 gray) {
        if (whole && symbologies.contains(Symbology.DATA_MATRIX) && !stop()) {
            budget.count();
            accept(MatrixReader.dataMatrixTrace(trace(gray), within()));
            boolean stamp = false;
            for (BarcodeHit hit : hits.list()) {
                if (hit.symbology() == Symbology.DATA_MATRIX) {
                    return;
                }
                stamp |= hit.attempt().equals("pdf417-fit");
            }
            if (stamp && Math.min(gray.width, gray.height) >= 800) {
                Transformed half = Geometry.boxDownscaled(gray, 2);
                accept(ScanFrame.moved(MatrixReader.dataMatrixTrace(TraceMatrix.of(half.image()), within()), half.toSource(), 0, 0));
            }
        }
    }

    /**
     * Whether a read with findAll that asks for Data Matrix has read one. A Data Matrix shows the locators
     * no sign, so the read of one is the only sign a frame gives of them, and sheets and labels carry
     * several: the variants then read the frame for Data Matrix even where everything the locators found
     * is read, and the mean threshold that findAll leaves out once something is read reads it for Data
     * Matrix as well ({@link #readMoreDataMatrix}).
     */
    private boolean dataMatrixRead() {
        if (!options.findAll() || !symbologies.contains(Symbology.DATA_MATRIX)) {
            return false;
        }
        for (BarcodeHit hit : hits.list()) {
            if (hit.symbology() == Symbology.DATA_MATRIX) {
                return true;
            }
        }
        return false;
    }

    /**
     * On a frame that gave a Data Matrix ({@link #dataMatrixRead}) and something before the variants, the
     * mean threshold, which findAll then leaves out, read for Data Matrix alone. A faint symbol, of ink a few tens of
     * levels darker than the paper, is read there and not on the frame, whose threshold the darker print
     * around it sets. The inverted frame and the illumination read a few more such symbols on scanned
     * pages, for three times the CPU time, and are left out.
     */
    private void readMoreDataMatrix(GrayU8 gray, AtomicReferenceArray<Object> built, boolean readFirst) {
        if (!readFirst || !dataMatrixRead() || stop()) {
            return;
        }
        Set<Symbology> dataMatrix = EnumSet.of(Symbology.DATA_MATRIX);
        runAttempts(List.of(() -> readVariant(GrayImages.luma(built(built, 1, () -> Thresholds.meanBits(gray))),
                PixelMap.IDENTITY, "adaptive-mean-dm", 0, true, dataMatrix, 0.68, true)));
    }

    /** False on the scan of a box of the frame ({@link #readBox}), which reads its box whole. */
    private boolean whole = true;

    /** How far around an unread QR finder ring or Aztec bullseye a box of {@link #unreadRingBoxes} reaches, in the sizes of the ring. */
    private static final double RING_REACH = 10;
    /** The largest share of the frame the boxes of {@link #unreadRingBoxes} may hold together. */
    private static final double CROP_SHARE = 0.3;

    /**
     * The boxes, in the frame, that reach {@link #RING_REACH} ring sizes around each QR finder ring and
     * Aztec bullseye not under one of {@code read}, those that overlap as one; none when a PDF417 sign that
     * {@link #everythingRead} counts lies unread, or the boxes hold more than {@link #CROP_SHARE} of the
     * frame together.
     */
    private List<int[]> unreadRingBoxes(GrayU8 gray, List<BarcodeHit> read) {
        if (symbologies.contains(Symbology.PDF_417)) {
            List<double[]> regions = linearRegions;
            for (Guard guard : matrixSigns.pdf417Guards()) {
                if (regions != null && !inRegion(guard.x(), guard.y(), regions) || !pdf417Sign(guard)) {
                    continue;
                }
                if (!signRead(read, guard.x(), guard.y())) {
                    return List.of();
                }
            }
        }
        List<int[]> boxes = new ArrayList<>();
        List<Ring> signs = new ArrayList<>(matrixSigns.qrRings());
        signs.addAll(matrixSigns.aztecRings());
        for (Ring ring : signs) {
            if (signRead(read, ring.x(), ring.y())) {
                continue;
            }
            double reach = Math.max(32, RING_REACH * ring.size());
            int[] box = {(int) Math.max(0, Math.floor(ring.x() - reach)), (int) Math.max(0, Math.floor(ring.y() - reach)),
                    (int) Math.min(gray.width, Math.ceil(ring.x() + reach)), (int) Math.min(gray.height, Math.ceil(ring.y() + reach))};
            if (box[2] - box[0] < 2 || box[3] - box[1] < 2) {
                return List.of();
            }
            // A box grown by one it overlaps may overlap another it did not.
            for (int i = 0; i < boxes.size(); i++) {
                int[] other = boxes.get(i);
                if (box[0] < other[2] && other[0] < box[2] && box[1] < other[3] && other[1] < box[3]) {
                    box = new int[]{Math.min(box[0], other[0]), Math.min(box[1], other[1]), Math.max(box[2], other[2]), Math.max(box[3], other[3])};
                    boxes.remove(i);
                    i = -1;
                }
            }
            boxes.add(box);
        }
        double area = 0;
        for (int[] box : boxes) {
            area += (double) (box[2] - box[0]) * (box[3] - box[1]);
        }
        return area > CROP_SHARE * gray.width * gray.height ? List.of() : boxes;
    }

    /**
     * Whether every QR finder ring and Aztec bullseye, and every PDF417 start or stop pattern in a
     * region of the locators that counts ({@link #pdf417Sign}), lies under one of {@code read}.
     */
    private boolean matrixSignsRead(List<BarcodeHit> read) {
        for (Ring ring : matrixSigns.qrRings()) {
            if (!signRead(read, ring.x(), ring.y())) {
                return false;
            }
        }
        for (Ring centre : matrixSigns.aztecRings()) {
            if (!signRead(read, centre.x(), centre.y())) {
                return false;
            }
        }
        if (symbologies.contains(Symbology.PDF_417)) {
            List<double[]> regions = linearRegions;
            for (Guard guard : matrixSigns.pdf417Guards()) {
                if (regions != null && !inRegion(guard.x(), guard.y(), regions) || !pdf417Sign(guard)) {
                    continue;
                }
                if (!signRead(read, guard.x(), guard.y())) {
                    return false;
                }
            }
        }
        return true;
    }

    /** The least tilt off level and upright, in degrees, of an unread box or strip that keeps the angles of aggressive mode after a read ({@link #unreadTilted}). */
    private static final int TILTED = 8;

    /**
     * Whether a box or strip of the linear locators that {@link #everythingRead} counts lies unread
     * at least {@link #TILTED} degrees off level and upright, or a PDF417 sign it counts lies unread:
     * what the ±15/±30 angles of aggressive mode may still read with findAll after fast mode read
     * something. Needs {@link #matrixEvidence}.
     */
    private boolean unreadTilted(GrayU8 gray) {
        if (postal()) {
            return true;
        }
        List<BarcodeHit> read = covering(hits.list(), gray);
        List<LinearBand.Crop> boxes = new ArrayList<>(counted(segments(gray, 16)));
        boxes.addAll(counted(barStrips(gray)));
        for (LinearBand.Crop box : boxes) {
            int off = Math.floorMod(box.degrees(), 90);
            if (Math.min(off, 90 - off) >= TILTED && !anyCovers(read, box)) {
                return true;
            }
        }
        if (symbologies.contains(Symbology.PDF_417)) {
            List<double[]> regions = linearRegions;
            for (Guard guard : matrixSigns.pdf417Guards()) {
                if (regions != null && !inRegion(guard.x(), guard.y(), regions) || !pdf417Sign(guard)) {
                    continue;
                }
                if (!signRead(read, guard.x(), guard.y())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The share of the segments of the box with most, or of the energy of the strongest strip, a box or strip needs to count. */
    private static final double STRONG = 0.5;
    /** The least height of a box, as a share of its width across the bars, that counts. */
    private static final double SHAPE = 0.2;

    /**
     * The boxes or strips of {@code crops} that {@link #everythingRead} asks a read for: the strong
     * ones ({@link #STRONG}), and not those shaped like a line of text, with bars shorter than
     * {@link #SHAPE} of the width across them. BarSegments fills its 16 boxes and BarStrips its 8
     * strips with lines of text and texture beside a code read: asked to cover all of them, a read
     * stopped on 5.6% of the Tapirscan set, and on 64% asked to cover these.
     */
    private static List<LinearBand.Crop> counted(List<LinearBand.Crop> crops) {
        double top = 0;
        for (LinearBand.Crop crop : crops) {
            top = Math.max(top, crop.strength);
        }
        List<LinearBand.Crop> kept = new ArrayList<>(crops.size());
        for (LinearBand.Crop crop : crops) {
            if (crop.strength >= STRONG * top && crop.height() >= SHAPE * crop.width()) {
                kept.add(crop);
            }
        }
        return kept;
    }

    /**
     * The rows and columns with a start or stop pattern from which a frame is taken to hold a PDF417 whose bars are too rough
     * to line up at full size. 75 of the 77 BarBeR photos with a PDF417 have as many; of 700 photos without one, those the
     * search took longest on, two thirds have fewer.
     */
    private static final int MANY_GUARDS = 8;

    /**
     * The PDF417 symbols whose start pattern shows and lies under no read, read from the gray ({@link Pdf417Fit}): on
     * the frame, and while a pattern is left, or none is read of {@link #MANY_GUARDS} of them, on the frame halved and
     * quartered, where thin ink and the grain of paper are gone. It takes no attempt, and comes before the variants, which measure the bars of the same symbols on one
     * threshold after another.
     */
    private void tryPdf417Fit(GrayU8 gray, AtomicReferenceArray<Object> built) {
        if (!symbologies.contains(Symbology.PDF_417) || !hits.isEmpty() && !options.findAll() || !pdf417Shown()) {
            return;
        }
        boolean read = hits.list().stream().anyMatch(hit -> hit.symbology() == Symbology.PDF_417);
        for (int factor = 1; factor <= 4 && Math.min(gray.width, gray.height) / factor >= 200; factor *= 2) {
            if (budget.outOfTime() || (read || factor > 1 && matrixSigns.pdf417Guards().size() < MANY_GUARDS) && !unreadPdf417()) {
                return;
            }
            Transformed frame = null;
            if (factor > 1) {
                int by = factor;
                frame = factor == 2 ? built(built, 3, () -> Geometry.boxDownscaled(gray, 2)) : Geometry.boxDownscaled(gray, by);
            }
            GrayU8 image = frame == null ? gray : frame.image();
            BlackMatrix black = frame == null && frameBlack != null
                    ? frameBlack : BinaryBitmap.hybrid(new GrayLuminanceSource(image)).getBlackMatrix();
            boolean thorough = matrixSigns.pdf417Guards().size() >= MANY_GUARDS || ScanFrame.pixels(image) < SMALL_FRAME * 4L;
            List<List<ImagePoint>> before = new ArrayList<>();
            for (BarcodeHit hit : hits.list()) {
                if (hit.corners().size() > 2) {
                    List<ImagePoint> corners = new ArrayList<>();
                    for (ImagePoint corner : hit.corners()) {
                        corners.add(new ImagePoint(corner.x() / factor, corner.y() / factor));
                    }
                    before.add(corners);
                }
            }
            for (Pdf417Fit.Found hit : Pdf417Fit.read(image, black, before, thorough)) {
                List<ImagePoint> corners = new ArrayList<>(4);
                for (ImagePoint corner : hit.corners()) {
                    corners.add(new ImagePoint(corner.x() * factor, corner.y() * factor));
                }
                hits.add(new BarcodeHit(hit.text(), Symbology.PDF_417, corners, hit.degrees(), 0.83, "pdf417-fit", hit.bytes(), "", hit.details()));
                read = true;
                if (!options.findAll()) {
                    return;
                }
            }
        }
    }

    /** Whether a PDF417 start or stop pattern that counts ({@link #pdf417Sign}) lies under no read. */
    private boolean unreadPdf417() {
        List<BarcodeHit> read = hits.list();
        for (Guard guard : matrixSigns.pdf417Guards()) {
            if (pdf417Sign(guard) && !signRead(read, guard.x(), guard.y())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@link #everythingRead} asks a read for the PDF417 start or stop pattern {@code guard}:
     * only with two more within 16 pixels across and 96 along, as the rows of a symbol give them.
     */
    private boolean pdf417Sign(Guard guard) {
        int near = 0;
        for (Guard other : matrixSigns.pdf417Guards()) {
            if (other != guard && (Math.abs(other.x() - guard.x()) <= 16 && Math.abs(other.y() - guard.y()) <= 96
                    || Math.abs(other.y() - guard.y()) <= 16 && Math.abs(other.x() - guard.x()) <= 96)) {
                near++;
            }
        }
        return near >= 2;
    }

    /**
     * The reads of {@code read} that may cover a box or a sign: those a read without findAll takes
     * at once ({@link #confirmedEarly}). A wrong EAN-13 the original read on one row covered its box,
     * and the read stopped before a variant read the right text that would have displaced it
     * ({@link HitCollector}): on our sets it kept 3 wrong reads in place of right ones.
     */
    private List<BarcodeHit> covering(List<BarcodeHit> read, GrayU8 gray) {
        List<BarcodeHit> kept = new ArrayList<>(read.size());
        for (BarcodeHit hit : read) {
            if (confirmations.computeIfAbsent(hit, h -> confirmedEarly(h, gray))) {
                kept.add(hit);
            }
        }
        return kept;
    }

    /** Whether each read {@link #covering} saw is confirmed, worked out once; on the calling thread only. */
    private final java.util.Map<BarcodeHit, Boolean> confirmations = new java.util.IdentityHashMap<>();

    private static boolean inRegion(double x, double y, List<double[]> regions) {
        for (double[] region : regions) {
            if (x >= region[0] && x <= region[2] && y >= region[1] && y <= region[3]) {
                return true;
            }
        }
        return false;
    }

    private static boolean signRead(List<BarcodeHit> read, double x, double y) {
        for (BarcodeHit hit : read) {
            if (inside(shape(hit), x, y)) {
                return true;
            }
        }
        return false;
    }

    /** The four corners of {@code box} in the frame, as x0, y0 … x3, y3. */
    private static double[] quad(LinearBand.Crop box) {
        double[] out = new double[8];
        double[][] corners = {{0, 0}, {box.width(), 0}, {box.width(), box.height()}, {0, box.height()}};
        for (int i = 0; i < 4; i++) {
            ImagePoint p = box.toSource().toSource(corners[i][0], corners[i][1]);
            out[2 * i] = p.x();
            out[2 * i + 1] = p.y();
        }
        return out;
    }

    /**
     * The area a read stands for: for a read on a scan line, a band along it, as high as two fifths
     * of its length each way for EAN and UPC (bars and digits) and a fifth for the others, at least
     * ten pixels, and a twentieth longer at each end; for a read with a polygon, the polygon grown by
     * 15% about its centre.
     */
    private static double[] shape(BarcodeHit hit) {
        List<ImagePoint> c = hit.corners();
        if (c.size() == 2) {
            double ax = c.get(0).x();
            double ay = c.get(0).y();
            double bx = c.get(1).x();
            double by = c.get(1).y();
            double length = Math.hypot(bx - ax, by - ay);
            if (length < 1) {
                return new double[0];
            }
            double ux = (bx - ax) / length;
            double uy = (by - ay) / length;
            boolean retail = hit.symbology() == Symbology.EAN_13 || hit.symbology() == Symbology.UPC_A
                    || hit.symbology() == Symbology.EAN_8 || hit.symbology() == Symbology.UPC_E;
            double half = Math.max(10, (retail ? 0.4 : 0.2) * length);
            double ext = 0.05 * length;
            double sx = ax - ux * ext;
            double sy = ay - uy * ext;
            double ex = bx + ux * ext;
            double ey = by + uy * ext;
            double nx = -uy * half;
            double ny = ux * half;
            return new double[]{sx + nx, sy + ny, ex + nx, ey + ny, ex - nx, ey - ny, sx - nx, sy - ny};
        }
        if (c.size() < 3) {
            return new double[0];
        }
        double cx = 0;
        double cy = 0;
        for (ImagePoint p : c) {
            cx += p.x();
            cy += p.y();
        }
        cx /= c.size();
        cy /= c.size();
        double[] out = new double[c.size() * 2];
        for (int i = 0; i < c.size(); i++) {
            out[2 * i] = cx + (c.get(i).x() - cx) * 1.15;
            out[2 * i + 1] = cy + (c.get(i).y() - cy) * 1.15;
        }
        return out;
    }

    /** Whether one of {@code read} covers {@code box} ({@link #covers}). */
    private static boolean anyCovers(List<BarcodeHit> read, LinearBand.Crop box) {
        if (read.isEmpty()) {
            return false;
        }
        double[] quad = quad(box);
        for (BarcodeHit hit : read) {
            if (covers(hit, quad)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code hit} covers the box {@code quad}: the centre of the box lies in its area
     * ({@link #shape}), or its scan line crosses the box, or the centre of its polygon lies in it.
     */
    private static boolean covers(BarcodeHit hit, double[] quad) {
        double bx = (quad[0] + quad[2] + quad[4] + quad[6]) / 4;
        double by = (quad[1] + quad[3] + quad[5] + quad[7]) / 4;
        if (inside(shape(hit), bx, by)) {
            return true;
        }
        List<ImagePoint> c = hit.corners();
        if (c.size() == 2) {
            ImagePoint a = c.get(0);
            ImagePoint b = c.get(1);
            if (inside(quad, a.x(), a.y()) || inside(quad, b.x(), b.y())) {
                return true;
            }
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) % 4;
                if (segmentsCross(a.x(), a.y(), b.x(), b.y(), quad[2 * i], quad[2 * i + 1], quad[2 * j], quad[2 * j + 1])) {
                    return true;
                }
            }
            return false;
        }
        if (c.size() >= 3) {
            double cx = 0;
            double cy = 0;
            for (ImagePoint p : c) {
                cx += p.x();
                cy += p.y();
            }
            return inside(quad, cx / c.size(), cy / c.size());
        }
        return false;
    }

    /** Whether ({@code x}, {@code y}) lies in the polygon {@code poly} (x0, y0, x1, y1 …), by crossings. */
    private static boolean inside(double[] poly, double x, double y) {
        int n = poly.length / 2;
        if (n < 3) {
            return false;
        }
        boolean in = false;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double xi = poly[2 * i];
            double yi = poly[2 * i + 1];
            double xj = poly[2 * j];
            double yj = poly[2 * j + 1];
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) {
                in = !in;
            }
        }
        return in;
    }

    private static boolean segmentsCross(double ax, double ay, double bx, double by, double cx, double cy, double dx, double dy) {
        double d1 = cross(cx, cy, dx, dy, ax, ay);
        double d2 = cross(cx, cy, dx, dy, bx, by);
        double d3 = cross(ax, ay, bx, by, cx, cy);
        double d4 = cross(ax, ay, bx, by, dx, dy);
        return (d1 > 0) != (d2 > 0) && (d3 > 0) != (d4 > 0);
    }

    private static double cross(double ax, double ay, double bx, double by, double px, double py) {
        return (bx - ax) * (py - ay) - (by - ay) * (px - ax);
    }

    /**
     * {@code formats} without what a variant of this frame has no sign of: QR, Micro QR and rMQR
     * without a finder ring, Aztec without a bullseye ({@link #matrixEvidence}), and PDF417
     * without a start or stop pattern in a region of the linear locators ({@link #pdf417Shown}).
     * Unchanged before the evidence is in.
     */
    private Set<Symbology> gated(Set<Symbology> formats) {
        if (!matrixSigns.collected() || formats.isEmpty()) {
            return formats;
        }
        EnumSet<Symbology> out = EnumSet.copyOf(formats);
        if (!matrixSigns.qrEvidence()) {
            out.removeAll(EnumSet.of(Symbology.QR_CODE, Symbology.MICRO_QR, Symbology.RMQR));
        }
        if (!matrixSigns.aztecEvidence()) {
            out.remove(Symbology.AZTEC);
        }
        if (!pdf417Shown()) {
            out.remove(Symbology.PDF_417);
        }
        return out;
    }

    /**
     * Whether a PDF417 start or stop pattern of the frame lies in a region of {@link #linearRegions},
     * or anywhere when there are no regions to go by. Each of the 73 PDF417 that variants read on
     * the snapshot photos, 31 in fast mode and 42 with findAll, had one there; of 300 KAIST photos
     * without a barcode, 144 have a pattern and a region, 94 a pattern in a region.
     */
    private boolean pdf417Shown() {
        List<double[]> regions = linearRegions;
        if (regions == null) {
            return !matrixSigns.pdf417Guards().isEmpty();
        }
        for (Guard guard : matrixSigns.pdf417Guards()) {
            for (double[] region : regions) {
                if (guard.x() >= region[0] && guard.x() <= region[2] && guard.y() >= region[1] && guard.y() <= region[3]) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * {@link #readImage} for a variant of the whole frame after the original attempts: its linear
     * readers read only the rows that cross a region of {@link #linearRegions}, the rows a symbol
     * the locators found lies on, and the rows along the edges of the frame ({@link #alongBorder}).
     */
    private List<BarcodeHit> readVariant(
            GrayU8 image,
            PixelMap toSource,
            String attempt,
            int degrees,
            boolean globalBinarizer,
            Set<Symbology> formats,
            double confidence,
            boolean multi
    ) {
        if (image.width < 2 || image.height < 2) {
            return null;
        }
        if (formats.isEmpty()) {
            return List.of();
        }
        return BitmapDecoder.read(image, toSource, attempt, degrees, confidence, formats, globalBinarizer, multi,
                options.eanAddOn(), linearRows(image.width, image.height, toSource));
    }

    /**
     * The first {@code limit} crops of {@link BarSegments} on the frame, found once: its list is
     * the same up to any limit, so a shorter one is the start of a longer one.
     */
    private List<LinearBand.Crop> segments(GrayU8 gray, int limit) {
        if (segments == null || segmentLimit < limit) {
            segments = BarSegments.find(gray, limit, fanout);
            segmentLimit = limit;
        }
        return segments.subList(0, Math.min(limit, segments.size()));
    }

    /**
     * The bounding boxes, in frame pixels and widened by {@link #REGION_MARGIN} of their longer
     * side, of the crops of {@link BarSegments}, as many as the band reads take, and the strips of
     * {@link BarStrips}. On 794 snapshot photos that a variant of the whole frame read, the middle
     * of the read lay in one of them on every photo, in the first of eight crops on 763; on photos
     * without a barcode the crops cover about an eighth of the frame, and a third of those photos
     * have none. Null when postal codes are asked for, which the locators do not find.
     */
    private List<double[]> linearRegions(GrayU8 gray) {
        if (linearRegions == null && !postal()) {
            int limit = options.findAll() ? 16 : 8;
            // The two locators are independent: found side by side, as the read waits for both.
            fanout.runAll(List.of(() -> segments(gray, limit), () -> barStrips(gray)));
            List<double[]> boxes = new ArrayList<>();
            for (LinearBand.Crop crop : segments(gray, limit)) {
                boxes.add(widened(crop));
            }
            for (LinearBand.Crop strip : barStrips(gray)) {
                boxes.add(widened(strip));
            }
            frameWidth = gray.width;
            frameHeight = gray.height;
            border = Math.max(BORDER_MIN, BORDER_SHARE * Math.min(gray.width, gray.height));
            linearRegions = boxes;
        }
        return linearRegions;
    }

    private boolean postal() {
        return symbologies.contains(Symbology.ROYAL_MAIL) || symbologies.contains(Symbology.JAPAN_POST);
    }

    private static double[] widened(LinearBand.Crop crop) {
        double x0 = Double.MAX_VALUE;
        double y0 = Double.MAX_VALUE;
        double x1 = -Double.MAX_VALUE;
        double y1 = -Double.MAX_VALUE;
        for (double[] corner : new double[][]{{0, 0}, {crop.width(), 0}, {crop.width(), crop.height()}, {0, crop.height()}}) {
            ImagePoint p = crop.toSource().toSource(corner[0], corner[1]);
            x0 = Math.min(x0, p.x());
            y0 = Math.min(y0, p.y());
            x1 = Math.max(x1, p.x());
            y1 = Math.max(y1, p.y());
        }
        double margin = REGION_MARGIN * Math.max(x1 - x0, y1 - y0);
        return new double[]{x0 - margin, y0 - margin, x1 + margin, y1 + margin};
    }

    /**
     * The rows of {@code image} turned by {@code degrees}, its map to the frame {@code toFrame},
     * that a read for {@code formats} needs: the rows of {@link #linearRows} and {@link #FILL_MARGIN}
     * around them, which the parallel strips that confirm an EAN read reach; null for every row
     * when a format reads the black matrix or there are no regions to go by.
     */
    private boolean[] filledRows(Set<Symbology> formats, PixelMap toFrame, GrayU8 image, int degrees) {
        for (Symbology symbology : formats) {
            if (!ROW_READERS.contains(symbology)) {
                return null;
            }
        }
        boolean quarter = Math.floorMod(degrees, 180) == 90;
        int width = quarter ? image.height : image.width;
        int height = quarter ? image.width : image.height;
        boolean[] rows = linearRows(width, height, toFrame);
        if (rows == null) {
            return null;
        }
        boolean[] filled = new boolean[height];
        int last = -FILL_MARGIN - 1;
        for (int y = 0; y < height; y++) {
            if (rows[y]) {
                for (int k = Math.max(0, Math.max(last + 1, y - FILL_MARGIN)); k <= Math.min(height - 1, y + FILL_MARGIN); k++) {
                    filled[k] = true;
                }
                last = Math.min(height - 1, y + FILL_MARGIN);
            }
        }
        return filled;
    }

    /**
     * Which rows of an image {@code width} by {@code height}, mapped to the frame by
     * {@code toSource}, cross a region of {@link #linearRegions} or run along an edge of the frame;
     * null for every row when there are no regions to go by.
     */
    private boolean[] linearRows(int width, int height, PixelMap toSource) {
        List<double[]> regions = linearRegions;
        if (regions == null) {
            return null;
        }
        boolean[] rows = new boolean[height];
        for (int y = 0; y < height; y++) {
            ImagePoint a = toSource.toSource(0, y + 0.5);
            ImagePoint b = toSource.toSource(width, y + 0.5);
            if (alongBorder(a, b)) {
                rows[y] = true;
                continue;
            }
            for (double[] region : regions) {
                if (crosses(a.x(), a.y(), b.x(), b.y(), region)) {
                    rows[y] = true;
                    break;
                }
            }
        }
        return rows;
    }

    /**
     * Whether a row from {@code a} to {@code b} runs along an edge of the frame, within
     * {@link #border} of it. The locators leave out a symbol the edge cuts: on the public tapirscan
     * benchmark twelve EAN-8 that only variants of the whole frame read lay with their scan line 4
     * to 80 pixels from an edge, outside every region.
     */
    private boolean alongBorder(ImagePoint a, ImagePoint b) {
        return a.y() < border && b.y() < border
                || a.y() > frameHeight - border && b.y() > frameHeight - border
                || a.x() < border && b.x() < border
                || a.x() > frameWidth - border && b.x() > frameWidth - border;
    }

    /** Whether the segment from ({@code ax}, {@code ay}) to ({@code bx}, {@code by}) meets the box {@code r}. */
    private static boolean crosses(double ax, double ay, double bx, double by, double[] r) {
        double t0 = 0;
        double t1 = 1;
        double dx = bx - ax;
        double dy = by - ay;
        // Clip against left, right, top and bottom without allocating two
        // four-element arrays for every segment/region pair in findAll.
        for (int i = 0; i < 4; i++) {
            double p = switch (i) {
                case 0 -> -dx;
                case 1 -> dx;
                case 2 -> -dy;
                default -> dy;
            };
            double q = switch (i) {
                case 0 -> ax - r[0];
                case 1 -> r[2] - ax;
                case 2 -> ay - r[1];
                default -> r[3] - ay;
            };
            if (p == 0) {
                if (q < 0) {
                    return false;
                }
            } else {
                double t = q / p;
                if (p < 0) {
                    t0 = Math.max(t0, t);
                } else {
                    t1 = Math.min(t1, t);
                }
                if (t0 > t1) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * What the variants of the fast ladder after the two original attempts are decoded for. The
     * Data Matrix detector traces every edge of an image in four directions and both polarities,
     * and on a photo of a linear code that was most of the fast mode's CPU. Without findAll, the
     * variants never read a Data Matrix on the 1225 sample images that the original attempts and
     * {@code dm-trace} with zxing-cpp's own binarizer did not. With findAll they still look for
     * one, because there a variant can add a second symbol.
     */
    private Set<Symbology> variantFormats() {
        if (options.findAll() || !symbologies.contains(Symbology.DATA_MATRIX)) {
            return symbologies;
        }
        EnumSet<Symbology> formats = EnumSet.copyOf(symbologies);
        formats.remove(Symbology.DATA_MATRIX);
        return formats;
    }

    /**
     * The least segments, the long edges of bars, a box of {@link BarSegments} holds for the frame to show a
     * linear symbol: the edges of six bars, where an EAN-8 has 22 and a UPC-E 17. Of the images of our
     * sets fast mode reads nothing on, every one on which the rest of aggressive mode reads a linear symbol
     * right has a box of 16 or more, all but one of 28; of the 22 such cases of the Tapirscan set three
     * blurred ones have 13, 12 and 6. Every second photo without a barcode has no box of 12.
     */
    static final int BAR_EDGES = 12;
    /** Frames of at most this many pixels are read for the matrix formats whatever they show: a symbol may fill them, and reading them costs little. */
    private static final long SMALL_FRAME = 640 * 480;

    /**
     * What is asked for and the frame shows a sign of, for the steps of aggressive mode after those of fast
     * mode read nothing. With a box of {@link #BAR_EDGES} that is every format, and the attempts stay as they
     * were. Without one the linear formats go, and the matrix formats with them unless there is a QR finder
     * ring, an Aztec bullseye a square fits or a patch of {@link TextureBoxes}, or the frame is small; PDF417
     * stays with one of those or a start or stop pattern ({@link #pdf417Shown}). A format that is not read by
     * default, for which this was not measured, stays.
     */
    private Set<Symbology> shown(GrayU8 gray) {
        if (postal() || barsShown(gray)) {
            return symbologies;
        }
        EnumSet<Symbology> shown = EnumSet.copyOf(symbologies);
        for (Symbology symbology : Symbology.defaults()) {
            if (symbology.linear()) {
                shown.remove(symbology);
            }
        }
        if (ScanFrame.pixels(gray) > SMALL_FRAME && !matrixSigns.qrEvidence() && matrixSigns.aztecRings().isEmpty() && TextureBoxes.find(gray).isEmpty()) {
            shown.removeAll(EnumSet.of(Symbology.QR_CODE, Symbology.MICRO_QR, Symbology.AZTEC, Symbology.DATA_MATRIX));
            if (!pdf417Shown()) {
                shown.remove(Symbology.PDF_417);
            }
        }
        return shown;
    }

    private boolean barsShown(GrayU8 gray) {
        for (LinearBand.Crop box : segments(gray, 16)) {
            if (box.strength >= BAR_EDGES) {
                return true;
            }
        }
        return false;
    }

    /**
     * What a rotated copy of the image is decoded for. The QR, Micro QR, Aztec and Data Matrix
     * detectors find a symbol at any angle, so a rotated copy only repeats their work: on the
     * 430 Arte-Lab frames and the zxing-cpp samples they never read a symbol there that the
     * upright image missed, and the one matrix read they did make was an Aztec inside a MaxiCode.
     * zxing-cpp rotates for its linear readers only. PDF417 stays, because its rows are read
     * along one axis.
     */
    private Set<Symbology> rotationFormats() {
        EnumSet<Symbology> formats = EnumSet.copyOf(symbologies);
        formats.removeAll(EnumSet.of(Symbology.QR_CODE, Symbology.MICRO_QR, Symbology.RMQR, Symbology.AZTEC, Symbology.DATA_MATRIX));
        return formats;
    }

    /**
     * Independent attempts, accepted in list order. A hit, the attempt cap or the deadline stops
     * the rest from being accepted. An attempt that could not run (too small an image) is not counted.
     */
    private void runAttempts(List<Callable<List<BarcodeHit>>> jobs) {
        fanout.inOrder(jobs, this::stop, found -> {
            if (found != null) {
                budget.count();
                accept(found);
            }
        });
    }

    private void tryOriginal(GrayLuminanceSource source, boolean global, String attempt, double confidence, boolean multi,
            Set<Symbology> formats) {
        if (stop()) {
            return;
        }
        budget.count();
        // Nothing runs beside the first attempts, so their matrix detectors run side by side.
        accept(BitmapDecoder.read(source, PixelMap.IDENTITY, attempt, 0, confidence, formats, global, multi, options.eanAddOn(),
                fanout.parallel() ? fanout::runAll : null, retailFirst));
    }

    private void tryBinary(GrayU8 binary, String attempt, boolean matrixOnly, double confidence) {
        tryGray(GrayImages.binaryToLuma(binary), PixelMap.IDENTITY, attempt, 0, true, matrixOnly, confidence, false);
    }

    private void tryGray(
            GrayU8 image,
            PixelMap toSource,
            String attempt,
            int degrees,
            boolean globalBinarizer,
            boolean matrixOnly,
            double confidence,
            boolean multi
    ) {
        tryGray(image, toSource, attempt, degrees, globalBinarizer, matrixOnly ? twoDimensional() : symbologies, confidence, multi);
    }

    private void tryGray(
            GrayU8 image,
            PixelMap toSource,
            String attempt,
            int degrees,
            boolean globalBinarizer,
            Set<Symbology> formats,
            double confidence,
            boolean multi
    ) {
        if (formats.isEmpty() || stop() || image.width < 2 || image.height < 2) {
            return;
        }
        List<Logged> log = budget.log();
        if (log != null) {
            log.add(new Logged(Logged.READ, BitmapDecoder.read(image, toSource, attempt, degrees, confidence, formats, globalBinarizer,
                    multi, options.eanAddOn()), null));
            return;
        }
        budget.count();
        accept(BitmapDecoder.read(image, toSource, attempt, degrees, confidence, formats, globalBinarizer, multi, options.eanAddOn()));
    }

    /**
     * As {@link #tryGray}, for a crop of a linear band: a read that lies on the scan line of a code
     * already read with other content ({@link #onReadLine}), or that shares the right half of an
     * EAN-13 read ({@link #sameRightHalf}), is left out, as with the crops of fast mode. With findAll
     * aggressive mode read 9 of its 10 wrong texts on the public tapirscan benchmark on band crops,
     * an EAN-8 or UPC-E across the bars of one it read right; this leaves out 4 of them, and on one
     * photo it hides the right read behind a wrong one read first.
     */
    private void tryBand(
            GrayU8 image,
            PixelMap toSource,
            String attempt,
            int degrees,
            boolean globalBinarizer,
            Set<Symbology> formats,
            double confidence,
            boolean multi
    ) {
        if (formats.isEmpty() || stop() || image.width < 2 || image.height < 2) {
            return;
        }
        List<Logged> log = budget.log();
        if (log != null) {
            log.add(new Logged(Logged.BAND, BitmapDecoder.read(image, toSource, attempt, degrees, confidence, formats, globalBinarizer,
                    multi, options.eanAddOn()), null));
            return;
        }
        budget.count();
        for (BarcodeHit hit : BitmapDecoder.read(image, toSource, attempt, degrees, confidence, formats, globalBinarizer, multi, options.eanAddOn())) {
            if (!sameRightHalf(hit) && !(options.findAll() && onReadLine(hit))) {
                hits.add(hit);
            }
        }
    }

    /** Every hit of {@code found}, if a read was made. */
    private void accept(List<BarcodeHit> found) {
        if (found == null) {
            return;
        }
        for (BarcodeHit hit : found) {
            hits.add(hit);
        }
    }

    private Set<Symbology> twoDimensional() {
        EnumSet<Symbology> formats = EnumSet.noneOf(Symbology.class);
        for (Symbology symbology : symbologies) {
            if (symbology.twoDimensional()) {
                formats.add(symbology);
            }
        }
        return formats;
    }

    private boolean stop() {
        return budget.stop(hits);
    }
}
