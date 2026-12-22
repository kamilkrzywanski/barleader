/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
import io.github.kamilkrzywanski.barleader.eval.AttemptStudy;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;

/** Classpath launcher so the library module needs no dependency on java.management. */
class StudyRotation {
    public static void main(String[] args) throws Exception {
        var cpu = ManagementFactory.getThreadMXBean();
        if (!cpu.isCurrentThreadCpuTimeSupported() || !cpu.isThreadCpuTimeEnabled()) {
            throw new IllegalStateException("Thread CPU timing required");
        }
        AttemptStudy.run(Path.of(args[0]), cpu::getCurrentThreadCpuTime);
    }
}
