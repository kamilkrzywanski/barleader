// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.wasm;

import org.teavm.extension.spi.substitution.SimpleSubstitutionPolicy;
import org.teavm.extension.spi.substitution.SubstitutionSink;

import java.util.Set;

/**
 * Points TeaVM at the classes in {@code shim} for the few Java classes that the reader names and
 * TeaVM's own class library lacks. Without them TeaVM compiles the classes of the JDK that runs
 * the build, which do not work in a browser and are not under the Apache License.
 */
public final class BrowserClasses extends SimpleSubstitutionPolicy {
    static final Set<String> SHIMS = Set.of(
            "java.awt.image.BufferedImage",
            "java.awt.image.WritableRaster",
            "java.io.ObjectStreamField",
            "java.lang.ExceptionInInitializerError",
            "java.util.concurrent.FutureTask",
            "java.util.concurrent.RejectedExecutionException",
            "java.util.concurrent.Semaphore",
            "java.util.concurrent.atomic.AtomicIntegerArray",
            "java.util.concurrent.atomic.AtomicReferenceArray",
            // The only two classes of the reader that look inside a Java 2D raster.
            "io.github.kamilkrzywanski.barleader.image.DirectGray",
            "io.github.kamilkrzywanski.barleader.image.RgbRows");

    @Override
    public void contribute(SubstitutionSink sink) {
        sink.selectClasses(SHIMS::contains).packagePrefix("io.github.kamilkrzywanski.barleader.wasm.shim.");
    }
}
