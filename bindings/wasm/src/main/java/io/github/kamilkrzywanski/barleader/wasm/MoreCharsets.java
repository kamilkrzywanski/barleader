// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.wasm;

import org.teavm.model.ClassHolder;
import org.teavm.model.ClassHolderTransformer;
import org.teavm.model.ClassHolderTransformerContext;
import org.teavm.model.MethodDescriptor;
import org.teavm.model.MethodHolder;
import org.teavm.model.emit.ProgramEmitter;
import org.teavm.model.emit.ValueEmitter;

import java.nio.charset.Charset;

/**
 * Makes the reader look its character sets up in {@link BrowserCharset}. Its own lookup falls back to
 * ISO-8859-1 without a word when the runtime lacks a set, as TeaVM lacks most.
 */
public final class MoreCharsets implements ClassHolderTransformer {
    private static final String TEXT_DECODER = "io.github.kamilkrzywanski.barleader.decode.TextDecoder";

    @Override
    public void transformClass(ClassHolder type, ClassHolderTransformerContext context) {
        if (!type.getName().equals(TEXT_DECODER)) {
            return;
        }
        replace(type, context, "available", "forName", String.class, Charset.class);
        replace(type, context, "utf", "unicode", byte[].class, Charset.class, String.class);
    }

    /** Lets {@code name} return what {@code successor} of {@link BrowserCharset} does; the signature ends with the result. */
    private static void replace(ClassHolder type, ClassHolderTransformerContext context, String name, String successor,
                                Class<?>... signature) {
        MethodHolder method = type.getMethod(new MethodDescriptor(name, signature));
        if (method == null) {
            throw new IllegalStateException(TEXT_DECODER + "." + name + " has changed. MoreCharsets must follow it.");
        }
        ProgramEmitter body = ProgramEmitter.create(method, context.getHierarchy());
        ValueEmitter[] arguments = new ValueEmitter[signature.length - 1];
        for (int i = 0; i < arguments.length; i++) {
            arguments[i] = body.var(i + 1, signature[i]);
        }
        body.invoke(BrowserCharset.class, successor, signature[arguments.length], arguments).returnValue();
    }
}
