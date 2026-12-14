/*
 * Copyright (C) 2014 The Android Open Source Project
 * Copyright (c) 1997, 2017, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.  Oracle designates this
 * particular file as subject to the "Classpath" exception as provided
 * by Oracle in the LICENSE file that accompanied this code.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * Please contact Oracle, 500 Oracle Parkway, Redwood Shores, CA 94065 USA
 * or visit www.oracle.com if you need additional information or have any
 * questions.
 */

/*
 * Rinlo adaptation, 2026-10-24: extract the complete Java fallback from AOSP
 * android-9.0.0_r1, libcore commit 5c2be05f23f66028ccebfd7de64a3673fee6e509,
 * ojluni/src/main/java/java/lang/ref/Reference.java. Change the package/class
 * and route API 28+ to the platform through an isolated nested class.
 * The Classpath exception is retained for this adaptation.
 * Source, license, hashes and distribution requirements:
 * third_party/aosp-reachability/README.md and LICENSE.
 */
package io.github.kangqiovo.rinlo.compat;

import android.annotation.TargetApi;
import android.os.Build;
import java.lang.ref.Reference;

/** Compatibility target for the three Trixnity JNI reachability-fence call sites. */
public final class ReachabilityFence {
    private ReachabilityFence() {}

    public static void reachabilityFence(Object ref) {
        if (Build.VERSION.SDK_INT >= 28) {
            Api28.reachabilityFence(ref);
        } else {
            fallback(ref);
        }
    }

    @TargetApi(28)
    private static final class Api28 {
        static void reachabilityFence(Object ref) {
            Reference.reachabilityFence(ref);
        }
    }

    // Android-changed: reachabilityFence implementation differs from OpenJDK9.
    private static void fallback(Object ref) {
        // This code is usually replaced by much faster intrinsic implementations.
        // It will be executed for tests run with the access checks interpreter in
        // ART, e.g. with --verify-soft-fail.  Since this is a volatile store, it
        // cannot easily be moved up past prior accesses, even if this method is
        // inlined.
        SinkHolder.sink = ref;
        // Leaving SinkHolder set to ref is unpleasant, since it keeps ref live
        // until the next reachabilityFence call. This causes e.g. 036-finalizer
        // to fail. Clear it again in a way that's unlikely to be optimizable.
        // The fact that finalize_count is volatile makes it hard to move the test up.
        if (SinkHolder.finalize_count == 0) {
            SinkHolder.sink = null;
        }
    }

    private static class SinkHolder {
        static volatile Object sink;

        // Ensure that sink looks live to even a reasonably clever compiler.
        private static volatile int finalize_count = 0;

        private static Object sinkUser = new Object() {
            @SuppressWarnings("deprecation")
            protected void finalize() {
                if (sink == null && finalize_count > 0) {
                    throw new AssertionError("Can't get here");
                }
                finalize_count++;
            }
        };
    }
}
