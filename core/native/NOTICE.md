# Native runtime notice

The files under `src/main/jniLibs` are standalone Android executables. They are
packaged with an ELF shared-object filename so Android extracts them into the
trusted `nativeLibraryDir`; they are not loaded as JNI libraries.

## QuickJS 2026-06-04

- Upstream: https://bellard.org/quickjs/
- Source archive: `quickjs-2026-06-04.tar.xz`
- Source SHA-256: `b376e839b322978313d929fd20663b11ba58b75df5a46c126dd19ea2fa70ad2a`
- License: MIT; see `licenses/QuickJS-LICENSE.txt`.
- Build: NDK r30.0.16248370, API 26, ET_DYN PIE, 16 KB LOAD alignment.

## FFmpeg 8.1.2

- Upstream: https://ffmpeg.org/
- Source archive: `ffmpeg-8.1.2.tar.xz`
- Source SHA-256: `464beb5e7bf0c311e68b45ae2f04e9cc2af88851abb4082231742a74d97b524c`
- License: LGPL 2.1 or later for this build; see `licenses/FFmpeg-LICENSE.md`
  and `licenses/FFmpeg-COPYING.LGPLv2.1.txt`.
- Build: NDK r30.0.16248370, API 26, static FFmpeg libraries, no GPL/nonfree
  components, no network protocols, 16 KB LOAD alignment.
- Enabled functionality is intentionally limited to local post-processing used
  by yt-dlp and the optional media tools: MP4/MKV/WebM remuxing, common
  demuxers/parsers, H.264/HEVC/VP8/VP9/AV1 decoding, native AAC/FLAC/PCM/MPEG-4/
  MJPEG/PNG/GIF encoding, and a small scale/palette/concat filter set. No GPL or
  nonfree external libraries are enabled.

Both binaries are rebuilt by `tools/build-native-runtimes.sh`. The script
verifies the source archive hashes, compiles arm64-v8a and x86_64, strips the
results, and rejects any ELF whose LOAD segments are not aligned to 16 KB.

FFmpeg is invoked as a separate process over file paths. It is not linked into
the Kotlin application. Corresponding source and the complete build script are
provided at the URLs above and in this repository.
