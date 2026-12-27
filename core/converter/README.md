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
`ConversionProgress(mediaTimeMillis, totalDurationMillis?, fraction?, speed?)`.

- `compress`: overloads for `ImageCompressOptions`, `VideoCompressOptions`, and
  `AudioCompressOptions`.
- `transcode`: overloads for `ImageTranscodeOptions`, `VideoTranscodeOptions`, and
  `AudioTranscodeOptions`.
- `makeGif(File, ...)`: video or animated/multi-frame image input with optional range, size,
  crop, frame rate, palette/dither, loop and speed controls.
- `makeGif(List<File>, ...)`: ordered JPEG/PNG/WebP still-image input sequence.
- `adjustAudio`: volume, fade-in/fade-out, M4A encoding, and audio extraction from video.

## Supported outputs

The bundled FFmpeg build is intentionally native-codec-only:

- Images: JPEG (`mjpeg`), PNG (`png`), GIF, APNG and WebP.
- Video: MP4 container with native `mpeg4` video and `aac` audio.
- Audio: M4A with `aac`.
- Animation: native `gif`/`apng` encoders and statically linked `libwebp` for WebP.

WebM and MP3 outputs are not exposed because their encoders are absent from the bundled binary.
Video `quality` is a 1–100 value mapped to FFmpeg's native MPEG-4 `qscale` range.

Outputs are written to `outputDirectory`; `outputFileName` is optional and must use the selected
format extension. Existing outputs are never overwritten. FFmpeg writes to a temporary sibling
file that is renamed only after a zero exit code, and partial files are removed on failure,
timeout, or cancellation.

Failures throw `ConversionException` with a stable `kind` and bounded `diagnostics`.

## Dependencies

- Runtime: `org.jetbrains.kotlinx:kotlinx-coroutines-android` (already in the version catalog).
- Test: JUnit 4.
- Native executable: existing `:core:native` `libffmpeg.so`; no FFmpeg binary is bundled here.
- WebP support uses the BSD-licensed static libwebp build configured in
  `tools/build-native-runtimes.sh`.
