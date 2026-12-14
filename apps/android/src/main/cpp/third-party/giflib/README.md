# GIFLIB

Rinlo vendors the decoder, encoder and their support files from GIFLIB revision `a8e3114a81f0987a61d06a41c99fd7cc2d58232c`. The revision contains the upstream GIF graphics-control fix and subsequent integer-overflow hardening. No source modifications are applied. [Upstream repository](https://sourceforge.net/p/giflib/code/) · [Revision mirror](https://github.com/aseprite/giflib/commit/a8e3114a81f0987a61d06a41c99fd7cc2d58232c) · [Debian fix tracking](https://security-tracker.debian.org/tracker/CVE-2026-26740)

The subset is MIT-licensed. The upstream `COPYING` and source notices are retained here, and the APK ships the attribution and full license as `META-INF/RINLO-GIFLIB-LICENSE.txt`.

The optimizer streams the input twice and holds at most one indexed frame. It truncates only unused trailing palette entries, retains palette indices, alpha, frame rectangles, interlace order, graphic control, loop extensions and logical dimensions, and writes a new file only when strictly smaller. Unknown drawing or application extensions use the original file. It runs only on owned local scratch files under fixed byte, frame and raster bounds.
