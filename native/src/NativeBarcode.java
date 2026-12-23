// SPDX-License-Identifier: Apache-2.0
import io.github.kamilkrzywanski.barleader.Barcode;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.BarcodeType;
import io.github.kamilkrzywanski.barleader.BarcodeWriter;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.Symbology;
import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.PinnedObject;
import org.graalvm.nativeimage.c.function.CEntryPoint;
import org.graalvm.nativeimage.c.function.CFunctionPointer;
import org.graalvm.nativeimage.c.function.InvokeCFunctionPointer;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.nativeimage.c.type.CDoublePointer;
import org.graalvm.nativeimage.c.type.CTypeConversion;
import org.graalvm.nativeimage.c.type.VoidPointer;

import java.nio.charset.CharacterCodingException;
import java.util.Arrays;
import java.util.EnumSet;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Private entry points behind native/include/barleader.h. */
public final class NativeBarcode {
    private static final BarcodeReader READER = BarcodeReader.sequential();
    private static final int MAX_PIXELS = 32_000_000;

    interface Hit extends CFunctionPointer {
        @InvokeCFunctionPointer
        void accept(VoidPointer user, CCharPointer format, CCharPointer text, int length, CCharPointer raw,
                    int bytes, int orientation, double confidence, CDoublePointer xy, int points);
    }

    interface Image extends CFunctionPointer {
        @InvokeCFunctionPointer
        void accept(VoidPointer user, CCharPointer pixels, int width, int height);
    }

    @CEntryPoint(name = "bl_engine_read")
    public static int decode(IsolateThread thread, CCharPointer pixels, int size, int width, int height,
                             int stride, int mode, int all, int timeout, CCharPointer formats,
                             Hit result, VoidPointer user) {
        try {
            if (pixels.isNull() || width <= 0 || height <= 0 || stride < width
                    || (long) (height - 1) * stride + width > size || timeout < 0
                    || formats.isNull() || result.isNull() || (all != 0 && all != 1)
                    || (long) width * height > MAX_PIXELS) {
                return -1;
            }
            ReadOptions options = switch (mode) {
                case 0 -> ReadOptions.fast();
                case 1 -> ReadOptions.quick();
                case 2 -> ReadOptions.aggressive();
                default -> throw new IllegalArgumentException();
            };
            String names = CTypeConversion.toJavaString(formats);
            if (!names.isEmpty()) {
                var types = EnumSet.noneOf(Symbology.class);
                for (String name : names.split(",", -1)) {
                    types.add(Symbology.valueOf(name));
                }
                options = options.symbologies(types);
            }
            if (timeout > 0) {
                options = options.timeBudgetMillis(timeout);
            }
            var input = CTypeConversion.asByteBuffer(pixels, size);
            byte[] gray = new byte[width * height];
            for (int y = 0; y < height; y++) {
                input.get(y * stride, gray, y * width, width);
            }
            var hits = READER.read(gray, width, height, options.findAll(all != 0));
            for (var hit : hits) {
                byte[] text = hit.text().getBytes(UTF_8);
                byte[] raw = hit.bytes();
                int n = hit.corners().size();
                double[] xy = new double[2 * n];
                for (int i = 0; i < n; i++) {
                    xy[2 * i] = hit.corners().get(i).x();
                    xy[2 * i + 1] = hit.corners().get(i).y();
                }
                try (var name = CTypeConversion.toCString(hit.symbology().name());
                     var message = PinnedObject.create(text);
                     var payload = PinnedObject.create(raw);
                     var corners = PinnedObject.create(xy)) {
                    result.accept(user, name.get(), message.addressOfArrayElement(0), text.length,
                            payload.addressOfArrayElement(0), raw.length, hit.orientationDegrees(),
                            hit.confidence(), corners.addressOfArrayElement(0), n);
                }
            }
            return hits.size();
        } catch (IllegalArgumentException invalid) {
            return -1;
        } catch (Throwable failure) {
            // No exception may cross a native entry point.
            return -3;
        }
    }

    @CEntryPoint(name = "bl_engine_write")
    public static int encode(IsolateThread thread, CCharPointer format, CCharPointer data, int length,
                             int scale, Image result, VoidPointer user) {
        try {
            if (format.isNull() || data.isNull() || length < 1 || length > 8192
                    || scale < 1 || scale > 512 || result.isNull()) {
                return -1;
            }
            var type = BarcodeType.valueOf(CTypeConversion.toJavaString(format));
            String text = UTF_8.newDecoder().decode(CTypeConversion.asByteBuffer(data, length)).toString();
            Barcode code = BarcodeWriter.encode(type, text);
            int bars = type.isLinear() ? Barcode.DEFAULT_BAR_HEIGHT : code.height();
            long width = (long) (code.width() + code.quietZoneLeft() + code.quietZoneRight()) * scale;
            long height = (long) (bars + code.quietZoneTop() + code.quietZoneBottom()) * scale;
            if (width * height > MAX_PIXELS) {
                return -2;
            }
            int w = (int) width;
            byte[] pixels = new byte[w * (int) height];
            Arrays.fill(pixels, (byte) 255);
            for (int y = 0; y < bars; y++) {
                int row = (y + code.quietZoneTop()) * scale * w;
                for (int x = 0; x < code.width(); x++) {
                    if (code.isDark(x, type.isLinear() ? 0 : y)) {
                        int start = row + (code.quietZoneLeft() + x) * scale;
                        Arrays.fill(pixels, start, start + scale, (byte) 0);
                    }
                }
                for (int dy = 1; dy < scale; dy++) {
                    System.arraycopy(pixels, row, pixels, row + dy * w, w);
                }
            }
            try (var image = PinnedObject.create(pixels)) {
                result.accept(user, image.addressOfArrayElement(0), w, (int) height);
            }
            return 0;
        } catch (IllegalArgumentException | CharacterCodingException invalid) {
            return -1;
        } catch (Throwable failure) {
            return -3;
        }
    }
}
