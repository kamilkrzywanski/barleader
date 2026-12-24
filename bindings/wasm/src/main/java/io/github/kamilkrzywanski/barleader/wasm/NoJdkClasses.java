// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.wasm;

import org.teavm.model.ClassHolder;
import org.teavm.model.ClassHolderTransformer;
import org.teavm.model.ClassHolderTransformerContext;

/**
 * Fails the build on a Java class that neither TeaVM's class library nor {@link BrowserClasses}
 * provides, which TeaVM would otherwise take from the JDK that runs the build.
 */
public final class NoJdkClasses implements ClassHolderTransformer {
    @Override
    public void transformClass(ClassHolder type, ClassHolderTransformerContext context) {
        String name = type.getName();
        if (!name.startsWith("java.") && !name.startsWith("javax.") && !name.startsWith("jdk.") && !name.startsWith("sun.")) {
            return;
        }
        int nested = name.indexOf('$');
        String outer = nested < 0 ? name : name.substring(0, nested);
        int simple = outer.lastIndexOf('.') + 1;
        String own = "org.teavm.classlib." + outer.substring(0, simple) + 'T' + outer.substring(simple);
        if (!BrowserClasses.SHIMS.contains(outer) && !exists(own) && !exists(outer.replace("java.time.", "org.threeten.bp."), outer)) {
            throw new IllegalStateException(name + " would be compiled from the JDK. Add it to BrowserClasses.");
        }
    }

    private static boolean exists(String name) {
        return NoJdkClasses.class.getClassLoader().getResource(name.replace('.', '/') + ".class") != null;
    }

    private static boolean exists(String name, String original) {
        return !name.equals(original) && exists(name);
    }
}
