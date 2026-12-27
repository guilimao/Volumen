# core:converter

Lightweight backend-only media conversion built on the `libffmpeg.so` already packaged by
`:core:native`. The module does not depend on app UI, download, settings, Hilt, or a media
framework.

## API

Construct with an Android `Context` to resolve
`applicationInfo.nativeLibraryDir/libffmpeg.so`, or pass an executable `File` explicitly:

```kotlin
val converter = MediaConverter(context)
val cancellation = ConversionCancellation()

val result = converter.compress(
    input = File(context.filesDir, "input.mp4"),
    outputDirectory = File(context.filesDir, "converted"),
    options = VideoCompressOptions(outputFormat = VideoFormat.MP4, quality = 75),
    cancellation = cancellation,
    timeoutMillis = MediaConverter.DEFAULT_TIMEOUT_MILLIS,
    onProgress = { progress -> /* update a backend observer */ },
)

cancellation.cancel() // optional one-shot cancellation
```

All operations are suspending functions and return `ConversionResult(outputFile, mediaKind,
sizeBytes, elapsedMillis)` after the output has been published. `onProgress` receives
`ConversionProgress(mediaTimeMillis, totalDurationMillis?, fraction?, speed?)`. Exceptions
thrown by `onProgress` are ignored so they cannot fail an already-published conversion.

- `compress` / `transcode`: overloads for `ImageCompressOptions`,
  `VideoCompressOptions`, `AudioCompressOptions` and their transcode counterparts.
- `ImageCompressOptions` / `ImageTranscodeOptions` accept still images (JPEG/PNG/WebP) and
  animated image containers (GIF/APNG), for which only the first frame is processed.
- `makeGif(File, ...)`: image or video input with optional range, size, crop, frame rate,
  palette/dither, loop and speed controls.
- `makeGif(List<File>, ...)`: ordered JPEG/PNG/WebP still-image input sequence. Supplying
  `frameDurationsMillis` selects variable-timing output; for GIF output the frames are staged
  into a converter-owned temporary directory with sequential `frame-%04d.<ext>` names and
  relative mtimes derived from the durations (a sentinel copy for the final frame also lives
  there), and the directory is removed in `finally`. The caller's input directory is never
  modified. Supplying `fps` (which defaults `useNativeFrameRate` to false) applies that fixed
  output rate on this path as well.
- `adjustAudio`: volume, fade-in/fade-out, M4A encoding, and audio extraction from video.
  Fade-out uses `afade=t=out:st=<duration - fade>:d=<fade>` (start clamped to 0); because the
  bundled FFmpeg has no `areverse` filter, the input duration is probed first. If it cannot be
  determined, `ConversionException(INVALID_INPUT, "无法确定媒体时长，无法应用淡出")` is thrown.

## Input formats

- Images: JPEG, PNG, WebP (all WebP inputs are treated as stills; the bundled FFmpeg has no
  animated WebP demuxer), plus GIF/APNG for first-frame image operations.
- Video: MP4, WebM, MKV, MOV, M4V, AVI, 3GP, OGV, GIF, APNG. AVI is supported as an input now
  that the bundled FFmpeg includes its demuxer. MP4 output can be used as input again because
  the bundled build includes the `mpeg4` decoder as well as the encoder.
- Audio: M4A, MP3, AAC, WAV, OGG, FLAC, OPUS.

## Supported outputs

The bundled FFmpeg build is intentionally native-codec-only:

- Images: JPEG (`mjpeg`), PNG (`png`).
- Video: MP4 container with native `mpeg4` video and `aac` audio.
- Audio: M4A with `aac`, written through the `mp4` muxer with an explicit `-f mp4` so it
  works even on binaries that lack the `ipod` muxer. Volume uses `volume`; fades use
  `afade`.
- Animation: native `gif`/`apng` encoders, statically linked `libwebp` for WebP, and
  `mpeg4` in MP4.

WebM and MP3 outputs are not exposed because their encoders are absent from the bundled binary.
Video `quality` is a 1–100 value mapped to FFmpeg's native MPEG-4 `qscale` range.

Outputs are written to `outputDirectory`; `outputFileName` is optional and must use the
selected format extension. Existing outputs are never overwritten. FFmpeg writes to a temporary
sibling file (name bounded to 255 bytes and preserving the extension) that is renamed only after
a zero exit code, a non-empty output file, and successful completion; partial files are removed
on failure, timeout, or cancellation. FFmpeg runs with stdin redirected from `/dev/null`.

## Limits and parsing safety

- Metadata is parsed from anchored FFmpeg banner lines (`Duration:`, `Stream #…: Video:`,
  `displaymatrix:`), never from attacker-controlled metadata printed before them. Width and
  height above 16384 or more than 64,000,000 pixels are rejected (metadata becomes null).
  Duration arithmetic is overflow-safe and rejects negative/non-finite components.
- The metadata probe reads stderr through a bounded line ring (at most 256 KiB total, 16 KiB per
  line), passes `-nostdin`, checks cancellation/timeout while waiting, and returns null instead
  of throwing on malformed or oversized output. Caller `timeoutMillis` is honored by
  `makeGif` and by audio fade-out probing.
- Animation `startSeconds` / `durationSeconds` are limited to 86400 seconds; crop rectangles
  must fit inside 16384×16384 (and the known source frame) using overflow-safe 64-bit checks.
  Positive durations below 0.0005 s are formatted as 0.001 instead of 0.000.
- `makeGif` rejects known source frames above 64,000,000 pixels; image sequences are limited to
  1000 frames and 268,000,000 total pixels. Mismatched `frameDurationsMillis` counts throw
  `ConversionException(INVALID_INPUT)`.
- The PNG animation scan stops at `IDAT`/animation control and inspects at most 4096 chunks
  without allocating chunk payloads.

Failures throw `ConversionException` with a stable `kind` and bounded `diagnostics`. FFmpeg 8
errors such as missing decoders/filters map to `CODEC_UNAVAILABLE`; output format/muxer
initialization failures map to `INVALID_OUTPUT`.

## Dependencies

- Runtime: `org.jetbrains.kotlinx:kotlinx-coroutines-android` (already in the version catalog).
- Test: JUnit 4.
- Native executable: existing `:core:native` `libffmpeg.so`; no FFmpeg binary is bundled here.
- WebP support uses the BSD-licensed static libwebp build configured in
  `tools/build-native-runtimes.sh`.
