# Third-party notices

Volumen uses the following upstream projects. Their code and assets remain under
their respective licenses. No Android application source was copied from the
reference projects; they were used only to validate architecture and platform
constraints.

| Component | Use | License / notice |
| --- | --- | --- |
| yt-dlp 2026.12.12 | Media extraction/download engine | Unlicense; `core/ytdlp/src/main/assets/yt-dlp-LICENSE.txt` |
| yt-dlp-ejs | JavaScript challenge solver bundled in the official yt-dlp ZIP | Unlicense, distributed with yt-dlp |
| gallery-dl 1.32.22 | Image platform and gallery extraction/download | GPL-2.0-only; `core/ytdlp/src/main/assets/gallery-dl-LICENSE.txt` |
| Chaquopy 17.2.0 | Embedded CPython 3.13 for Android | MIT; https://chaquo.com/chaquopy/license/ |
| CPython 3.11 | Python runtime | PSF License Agreement; https://docs.python.org/3/license.html |
| QuickJS 2026-06-04 | Offline JavaScript runtime for EJS | MIT; `core/native/licenses/QuickJS-LICENSE.txt` |
| FFmpeg 8.1.2 | Local merge/remux/audio post-processing | LGPL 2.1+; `core/native/licenses/` and `core/native/NOTICE.md` |
| libwebp 1.6.0 | Animated WebP encoding | BSD 3-Clause; `core/native/licenses/libwebp-LICENSE.txt` |
| OkHttp 4.12.0 | HTTPS release metadata and runtime downloads | Apache-2.0 |
| Bouncy Castle 1.87 | OpenPGP signature verification | MIT-style Bouncy Castle license |
| Jetpack Compose / Material 3 / Navigation / Lifecycle / Room / DataStore / WorkManager | Android UI and persistence | Apache-2.0 |
| Hilt / Dagger | Dependency injection | Apache-2.0 |
| Kotlin / kotlinx.serialization / Coroutines | Language and concurrency | Apache-2.0 |
| Coil | Thumbnail loading | Apache-2.0 |
| AndroidX Media3 1.11.2 | Video preview and Transformer-based non-linear trimming | Apache-2.0 |
| android-gif-drawable 1.2.34 | GIF frame decoding for animation-preserving trim export | MIT |

Reference projects consulted for design evidence include
[Seal](https://github.com/JunkFood02/Seal),
[YTDLnis](https://github.com/deniscerri/ytdlnis),
[youtubedl-android](https://github.com/yausername/youtubedl-android), and
[Now in Android](https://github.com/android/nowinandroid). Their source code is
not included in Volumen.

[AkariDroid](https://github.com/takusan23/AkariDroid) (Apache-2.0) was also
consulted for timed canvas layers, touch editing, undo/redo, and the principle
of sharing one render model between preview and export. Volumen implements the
feature with AndroidX Media3 `CanvasOverlay`; no AkariDroid source is included.

Before publishing a release, review the licenses of all resolved Gradle/Python
dependencies and retain their notices in the distributed application.

Independent gallery-dl runtime updates use the official PyPI HTTPS wheel and its
SHA-256 digest. gallery-dl does not provide an artifact-level GPG signature or
PyPI provenance; this weaker trust model is disclosed in the app settings.
