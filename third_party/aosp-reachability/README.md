# AOSP reachability fence compatibility code

Rinlo includes a narrowly scoped adaptation of the complete Android 9 Java
`Reference.reachabilityFence` fallback so that Trixnity 5.10.1's JNI lifecycle
bridge can run on Android API 26 and 27. No native binary, cryptographic
algorithm, serialized key format, or Matrix protocol is changed.

## Fixed upstream source

- Project: Android Open Source Project, `platform/libcore`.
- Tag: `android-9.0.0_r1`.
- Commit: `5c2be05f23f66028ccebfd7de64a3673fee6e509`.
- [Reference.java](https://android.googlesource.com/platform/libcore/+/5c2be05f23f66028ccebfd7de64a3673fee6e509/ojluni/src/main/java/java/lang/ref/Reference.java), original lines 283–315.
- [Upstream license notice](https://android.googlesource.com/platform/libcore/+/5c2be05f23f66028ccebfd7de64a3673fee6e509/ojluni/NOTICE). `LICENSE` is its complete embedded `START LICENSE file` section, including the Classpath exception, without unrelated notices.
- `Reference.upstream.java` is a byte-for-byte source copy, SHA-256
  `bfdae99db647df0d7370768daada636d35c0a4c53f939514d9bdb05e1cac95ee`.
- Complete original `ojluni/NOTICE` SHA-256:
  `cb41b8e3c007df5129056379cc855c5d0e9b39df7e710ca8f0cba66d8d66b0a1`.

## Adaptation made on 2026-10-24

The adapted source is
`shared/src/androidMain/java/io/github/kangqiovo/rinlo/compat/ReachabilityFence.java`.
The package and containing class change; the platform method is used on API 28+
through a separate nested class. API 26/27 execute the extracted fallback.
The fallback method is renamed to `fallback` and made private. A deprecation
warning annotation is added to the inherited finalizer. The complete volatile
sink, volatile finalizer counter, deliberately retained `sinkUser`, finalizer
body and conditional clearing are retained. The original copyright and license
header remain in the adapted file, and the Classpath exception is retained.

`shared/consumer-rules.pro` must be consumed by the Android library and final
application. It keeps the helper and every nested class without permitting R8
optimization; the deliberately retained finalizer must not be removed. The
build must redirect all three Trixnity 5.10.1 JNI call sites, including the
`Reference.reachabilityFence` call in `Native_jniKt` and both inherited
`PhantomReference.reachabilityFence` calls in `CleanableImpl`. Transforming only
the first observed failing call is insufficient.

## License and source delivery

This adapted file is **GPL-2.0-only with the Classpath exception**, not Apache
2.0. The full license and exception are in `LICENSE`. The exception permits
linking independent modules subject to its conditions; it does not remove the
GPL obligations for this adapted code itself.

When distributing an APK containing this helper, accompany the delivery with
its complete corresponding source, this directory (including `LICENSE` and
the upstream source), and the build/transform and keep-rule source needed to
rebuild the adapted component. Preserve copyright notices, the license,
the Classpath exception and this record of modifications. Do not describe the
helper as Apache-licensed or assume the exception removes source-delivery
obligations.

## Validation scope

`ReachabilityFenceTest` checks normal invocation, including null, on the real
Android runtime. `VodozemacAndroidCompatibilityTest` exercises 64 native account
create/sign/close/pickle-restore cycles with concurrent bounded allocation, GC
and finalization pressure. These tests provide runtime regression evidence;
they cannot prove every possible GC schedule. Run them on API 26 and a current
Android runtime, with final DEX call sites checked and a minified build checked
before release. The unmodified SDK failure on API26 was a real
`NoSuchMethodError` at `CleanableImpl.<init>(Native.jni.kt:114)`.
