// SPDX-License-Identifier: Apache-2.0
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.Symbology;
import org.graalvm.nativeimage.IsolateThread;
import org.graalvm.nativeimage.c.function.CEntryPoint;
import org.graalvm.nativeimage.c.type.CCharPointer;
import org.graalvm.nativeimage.c.type.CTypeConversion;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.EnumSet;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Private ABI shared with the Python package. Both buffers belong to the caller. */
public final class PythonReader {
    private static final BarcodeReader READER = BarcodeReader.sequential();

    private static void field(DataOutputStream out, byte[] bytes) throws IOException {
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    @CEntryPoint(name = "bl_decode")
    public static int decode(IsolateThread thread, CCharPointer pixels, int size, int width, int height,
                             int stride, int mode, int all, int timeout, CCharPointer formats,
                             CCharPointer result, int capacity) {
        try {
            if (pixels.isNull() || width <= 0 || height <= 0 || stride < width
                    || (long) (height - 1) * stride + width > size || timeout < 0
                    || formats.isNull() || result.isNull() || capacity < 0) {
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
                for (String name : names.split(",")) {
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
            var buffer = new ByteArrayOutputStream();
            var out = new DataOutputStream(buffer);
            // Big-endian, length-prefixed fields preserve binary payloads and embedded NULs.
            out.writeInt(hits.size());
            for (var hit : hits) {
                field(out, hit.symbology().name().getBytes(UTF_8));
                field(out, hit.text().getBytes(UTF_8));
                field(out, hit.bytes());
                out.writeInt(hit.orientationDegrees());
                out.writeDouble(hit.confidence());
                out.writeInt(hit.corners().size());
                for (var point : hit.corners()) {
                    out.writeDouble(point.x());
                    out.writeDouble(point.y());
                }
            }
            if (buffer.size() > capacity) {
                return -2;
            }
            CTypeConversion.asByteBuffer(result, capacity).put(buffer.toByteArray());
            return buffer.size();
        } catch (IllegalArgumentException invalid) {
            return -1;
        } catch (Throwable failure) {
            // No Java exception may escape into the Python interpreter.
            return -3;
        }
    }
}
