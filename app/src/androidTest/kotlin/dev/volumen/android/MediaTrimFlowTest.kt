@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android

import android.app.Instrumentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.media3.common.C
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.volumen.android.ui.library.MediaCanvasItem
import dev.volumen.android.ui.library.MediaCanvasType
import dev.volumen.android.ui.library.NleClip
import dev.volumen.android.ui.library.NleExportOptions
import dev.volumen.android.ui.library.NleGifLoopMode
import dev.volumen.android.ui.library.NleMediaSource
import dev.volumen.android.ui.library.NleProject
import dev.volumen.android.ui.library.NleTrack
import dev.volumen.android.ui.library.NleTrackType
import dev.volumen.android.ui.library.NleVideoCodec
import dev.volumen.android.ui.library.MediaTrimEntryPoint
import dev.volumen.android.ui.library.MediaTrimExportKind
import dev.volumen.android.ui.library.MediaTrimExportState
import dev.volumen.android.ui.library.MediaTrimPhase
import dev.volumen.android.ui.library.MediaTrimRepository
import dev.volumen.android.ui.library.MediaTrimRequest
import dev.volumen.android.ui.library.TrimSegment
import dev.volumen.android.ui.library.firstUncoveredTrimRange
import dev.volumen.android.ui.library.mediaTrimComposition
import dev.volumen.android.ui.library.mediaTrimOutputFileName
import dev.volumen.android.ui.library.moved
import dev.volumen.android.ui.library.splitAtSourcePosition
import dev.volumen.android.ui.library.totalOutputDurationMs
import dev.volumen.android.ui.library.trimTimelinePositionAt
import dev.volumen.model.DownloadOutput
import dev.volumen.model.DownloadRequest
import dev.volumen.model.DownloadStatus
import dev.volumen.model.DownloadTask
import dev.volumen.model.MediaKind
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pl.droidsonroids.gif.GifDrawable

@RunWith(AndroidJUnit4::class)
class MediaTrimFlowTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun exportsReorderedSpeedChangedVideoWithMedia3AtOriginalResolution() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val entryPoint = EntryPointAccessors.fromApplication(context, MediaTrimEntryPoint::class.java)
        val input = copyAsset(context, "sample.mp4")
        val task = fixtureTask(input, MediaKind.VIDEO)
        val output = task.outputs.single()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val result = startAndAwait(
                instrumentation = instrumentation,
                repository = entryPoint.mediaTrimRepository(),
                task = task,
                output = output,
                request = MediaTrimRequest(
                    segments = listOf(
                        TrimSegment("first", 100, 400),
                        TrimSegment("second", 500, 800, speed = 2f),
                    ),
                ),
            )
            assertEquals(result.error, MediaTrimPhase.COMPLETED, result.phase)
            assertTrue(requireNotNull(result.outputName).startsWith("${input.nameWithoutExtension}_edit_"))
            val uri = Uri.parse(requireNotNull(result.outputUri))
            try {
                val record = requireNotNull(entryPoint.downloadRepository().getTask(requireNotNull(result.completedTaskId)))
                assertEquals(DownloadStatus.COMPLETED, record.status)
                assertEquals(MediaKind.VIDEO, record.request.mediaKind)
                assertEquals("AndroidX Media3 Transformer", record.request.engine)
                assertTrue(record.request.formatLabel.contains("Composition"))
                assertEquals(1, record.outputs.size)

                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    assertEquals(64, retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt())
                    assertEquals(64, retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt())
                    val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()
                    assertTrue("Unexpected edit duration: $durationMs", durationMs != null && durationMs in 400..700)
                    val extractor = MediaExtractor()
                    val trackTypes = buildList {
                        extractor.setDataSource(context, uri, null)
                        for (index in 0 until extractor.trackCount) {
                            add(extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME))
                        }
                    }
                    extractor.release()
                    assertTrue("Unexpected audio track: $trackTypes", trackTypes.none { it?.startsWith("audio/") == true })
                } finally {
                    retriever.release()
                }
            } finally {
                context.contentResolver.delete(uri, null, null)
                result.completedTaskId?.let { entryPoint.downloadRepository().delete(it) }
            }
        } finally {
            scenario.close()
            input.delete()
        }
    }

    @Test
    fun trimsAnimatedGifThroughExplicitCompatibilityExporter() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val entryPoint = EntryPointAccessors.fromApplication(context, MediaTrimEntryPoint::class.java)
        val input = copyAsset(context, "test.gif")
        val task = fixtureTask(input, MediaKind.GIF)
        val output = task.outputs.single()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val result = startAndAwait(
                instrumentation = instrumentation,
                repository = entryPoint.mediaTrimRepository(),
                task = task,
                output = output,
                request = MediaTrimRequest(listOf(TrimSegment("gif", 0, 300))),
            )
            assertEquals(result.error, MediaTrimPhase.COMPLETED, result.phase)
            assertEquals("${input.nameWithoutExtension}_edit_01.gif", result.outputName)
            val uri = Uri.parse(requireNotNull(result.outputUri))
            try {
                val record = requireNotNull(entryPoint.downloadRepository().getTask(requireNotNull(result.completedTaskId)))
                assertEquals(DownloadStatus.COMPLETED, record.status)
                assertEquals(MediaKind.GIF, record.request.mediaKind)
                assertEquals("FFmpeg (GIF compatibility)", record.request.engine)
                assertEquals("image/gif", context.contentResolver.getType(uri))
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val header = ByteArray(6)
                    var offset = 0
                    while (offset < header.size) {
                        val read = stream.read(header, offset, header.size - offset)
                        if (read < 0) break
                        offset += read
                    }
                    assertEquals(6, offset)
                    assertTrue(String(header, Charsets.US_ASCII).startsWith("GIF8"))
                }
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("无法读取裁剪后的 GIF")
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                assertEquals(32, options.outWidth)
                assertEquals(32, options.outHeight)
                val drawable = GifDrawable(bytes)
                try {
                    assertTrue("Trimmed GIF lost animation frames", drawable.numberOfFrames >= 2)
                    assertEquals(200, drawable.getFrameDuration(0))
                    assertEquals(100, drawable.getFrameDuration(1))
                } finally {
                    drawable.recycle()
                }
                val probeFile = File.createTempFile("media-trim-gif-", ".gif", context.cacheDir)
                try {
                    probeFile.writeBytes(bytes)
                    val metadata = requireNotNull(dev.volumen.converter.MediaConverter(context).probeMetadata(probeFile))
                    val durationMs = (requireNotNull(metadata.durationSeconds) * 1_000).toInt()
                    assertTrue("Unexpected GIF duration: $durationMs", durationMs in 150..500)
                } finally {
                    probeFile.delete()
                }
            } finally {
                context.contentResolver.delete(uri, null, null)
                result.completedTaskId?.let { entryPoint.downloadRepository().delete(it) }
            }
        } finally {
            scenario.close()
            input.delete()
        }
    }

    @Test
    fun exportsGifSegmentsInEditedOrderWithPerSegmentSpeed() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val entryPoint = EntryPointAccessors.fromApplication(context, MediaTrimEntryPoint::class.java)
        val input = copyAsset(context, "test.gif")
        val task = fixtureTask(input, MediaKind.GIF)
        val output = task.outputs.single()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val result = startAndAwait(
                instrumentation = instrumentation,
                repository = entryPoint.mediaTrimRepository(),
                task = task,
                output = output,
                request = MediaTrimRequest(
                    segments = listOf(
                        TrimSegment("second-source-frame", 200, 400),
                        TrimSegment("first-source-frame", 0, 200, speed = 2f),
                    ),
                ),
            )
            assertEquals(result.error, MediaTrimPhase.COMPLETED, result.phase)
            val uri = Uri.parse(requireNotNull(result.outputUri))
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("无法读取拼接后的 GIF")
                val source = GifDrawable(input)
                val edited = GifDrawable(bytes)
                try {
                    assertEquals(2, edited.numberOfFrames)
                    assertEquals(200, edited.getFrameDuration(0))
                    assertEquals(100, edited.getFrameDuration(1))
                    val sourceFirst = source.seekToFrameAndGet(0)
                    val sourceSecond = source.seekToFrameAndGet(1)
                    val editedFirst = edited.seekToFrameAndGet(0)
                    assertTrue(
                        "First output frame should come from the reordered second source frame",
                        averagePixelDifference(editedFirst, sourceSecond) <
                            averagePixelDifference(editedFirst, sourceFirst),
                    )
                } finally {
                    source.recycle()
                    edited.recycle()
                }
            } finally {
                context.contentResolver.delete(uri, null, null)
                result.completedTaskId?.let { entryPoint.downloadRepository().delete(it) }
            }
        } finally {
            scenario.close()
            input.delete()
        }
    }

    @Test
    fun clipExportsUseOriginalNameAndMediaStoreDeduplication() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val entryPoint = EntryPointAccessors.fromApplication(context, MediaTrimEntryPoint::class.java)
        val input = copyAsset(context, "test.gif")
        val task = fixtureTask(input, MediaKind.GIF)
        val output = task.outputs.single()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val results = mutableListOf<MediaTrimExportState>()
        try {
            repeat(2) {
                results += startAndAwait(
                    instrumentation = instrumentation,
                    repository = entryPoint.mediaTrimRepository(),
                    task = task,
                    output = output,
                    request = MediaTrimRequest(
                        segments = listOf(TrimSegment("clip", 0, 300)),
                        exportKind = MediaTrimExportKind.CLIP,
                    ),
                )
            }
            assertTrue(results.all { it.phase == MediaTrimPhase.COMPLETED })
            assertNotEquals(results[0].outputName, results[1].outputName)
            assertEquals("${input.nameWithoutExtension}_clip_01.gif", results[0].outputName)
            assertEquals("${input.nameWithoutExtension}_clip_02.gif", results[1].outputName)
        } finally {
            results.forEach { result ->
                result.outputUri?.let { context.contentResolver.delete(Uri.parse(it), null, null) }
                result.completedTaskId?.let { entryPoint.downloadRepository().delete(it) }
            }
            scenario.close()
            input.delete()
        }
    }

    @Test
    fun burnsTimedCanvasTextIntoVideoAtAbsoluteTimelinePosition() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val entryPoint = EntryPointAccessors.fromApplication(context, MediaTrimEntryPoint::class.java)
        val input = copyAsset(context, "sample.mp4")
        val task = fixtureTask(input, MediaKind.VIDEO)
        val output = task.outputs.single()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val result = startAndAwait(
                instrumentation = instrumentation,
                repository = entryPoint.mediaTrimRepository(),
                task = task,
                output = output,
                request = MediaTrimRequest(
                    segments = listOf(
                        TrimSegment("first", 0, 300),
                        TrimSegment("second", 400, 700, speed = 2f),
                    ),
                    canvasItems = listOf(
                        MediaCanvasItem(
                            id = "title",
                            type = MediaCanvasType.TEXT,
                            startMs = 300,
                            endMs = 450,
                            color = Color.MAGENTA,
                            x = 0.05f,
                            y = 0.1f,
                            width = 0.9f,
                            height = 0.8f,
                            text = "HELLO",
                        ),
                    ),
                ),
            )
            assertEquals(result.error, MediaTrimPhase.COMPLETED, result.phase)
            val uri = Uri.parse(requireNotNull(result.outputUri))
            try {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    val before = requireNotNull(retriever.getFrameAtTime(100_000, MediaMetadataRetriever.OPTION_CLOSEST))
                    val during = requireNotNull(retriever.getFrameAtTime(400_000, MediaMetadataRetriever.OPTION_CLOSEST))
                    try {
                        val beforeCount = magentaPixelCount(before)
                        val duringCount = magentaPixelCount(during)
                        assertTrue(
                            "Canvas text was not burned into the second segment at its absolute timeline offset " +
                                "(before=$beforeCount, during=$duringCount)",
                            duringCount > beforeCount + 10,
                        )
                    } finally {
                        before.recycle()
                        during.recycle()
                    }
                } finally {
                    retriever.release()
                }
            } finally {
                context.contentResolver.delete(uri, null, null)
                result.completedTaskId?.let { entryPoint.downloadRepository().delete(it) }
            }
        } finally {
            scenario.close()
            input.delete()
        }
    }

    @Test
    fun exportsMultiTrackProjectWithOverlayVideoClip() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val entryPoint = EntryPointAccessors.fromApplication(context, MediaTrimEntryPoint::class.java)
        val input = copyAsset(context, "sample.mp4")
        val task = fixtureTask(input, MediaKind.VIDEO)
        val output = task.outputs.single()
        val source = NleMediaSource(
            id = "sample",
            name = input.name,
            uri = output.uri,
            mime = "video/mp4",
            durationMs = 1_000,
            width = 64,
            height = 64,
            hasVideo = true,
            hasAudio = false,
        )
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(
                NleTrack("overlay", NleTrackType.VIDEO, "Video 2"),
                NleTrack("background", NleTrackType.VIDEO, "Video 1"),
            ),
            clips = listOf(
                NleClip("base-clip", "sample", "background", 0, 0, 400),
                NleClip("overlay-clip", "sample", "overlay", 100, 200, 400),
            ),
            width = 64,
            height = 64,
        )
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val result = startAndAwait(
                instrumentation = instrumentation,
                repository = entryPoint.mediaTrimRepository(),
                task = task,
                output = output,
                request = MediaTrimRequest(
                    segments = listOf(TrimSegment("nle", 0, 400)),
                    project = project,
                ),
            )
            assertEquals(result.error, MediaTrimPhase.COMPLETED, result.phase)
            val uri = Uri.parse(requireNotNull(result.outputUri))
            try {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    assertEquals(64, retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt())
                    assertEquals(64, retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt())
                    val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()
                    assertTrue("Unexpected multi-track duration: $durationMs", durationMs != null && durationMs in 350..500)
                } finally {
                    retriever.release()
                }
            } finally {
                context.contentResolver.delete(uri, null, null)
                result.completedTaskId?.let { entryPoint.downloadRepository().delete(it) }
            }
        } finally {
            scenario.close()
            input.delete()
        }
    }

    @Test
    fun exportsNleProjectWithCustomResolutionFrameRateAndCodec() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val entryPoint = EntryPointAccessors.fromApplication(context, MediaTrimEntryPoint::class.java)
        val input = copyAsset(context, "sample.mp4")
        val task = fixtureTask(input, MediaKind.VIDEO)
        val output = task.outputs.single()
        val source = NleMediaSource(
            id = "sample",
            name = input.name,
            uri = output.uri,
            mime = "video/mp4",
            durationMs = 1_000,
            width = 64,
            height = 64,
            hasVideo = true,
            hasAudio = false,
        )
        // The sample is 10 fps. Exporting at 24 fps must retime the pipeline to a constant 24 fps
        // (reusing frames for the slower source) instead of leaving the 10 fps rate untouched.
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(NleTrack("video", NleTrackType.VIDEO, "Video")),
            clips = listOf(NleClip("clip", "sample", "video", 0, 0, 1_000)),
            width = 64,
            height = 64,
        )
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val h264 = startAndAwait(
                instrumentation = instrumentation,
                repository = entryPoint.mediaTrimRepository(),
                task = task,
                output = output,
                request = MediaTrimRequest(
                    segments = listOf(TrimSegment("nle", 0, 1_000)),
                    project = project,
                    projectName = "自定义导出",
                    exportOptions = NleExportOptions(
                        width = 32,
                        height = 32,
                        frameRate = 24,
                        videoCodec = NleVideoCodec.H264,
                        videoBitrateKbps = 1_000,
                        audioBitrateKbps = 128,
                    ),
                ),
            )
            assertEquals(h264.error, MediaTrimPhase.COMPLETED, h264.phase)
            assertTrue(
                "Project name should drive the output file name: ${h264.outputName}",
                requireNotNull(h264.outputName).startsWith("自定义导出_edit_"),
            )
            val h264Uri = Uri.parse(requireNotNull(h264.outputUri))
            try {
                val info = inspectVideoTrack(context, h264Uri)
                assertEquals("video/avc", info.mime)
                assertEquals(32, info.width)
                assertEquals(32, info.height)
                assertTrue("Unexpected container frame rate: ${info.frameRate}", info.frameRate in 23..25)
                assertTrue(
                    "Expected ~24 fps from timestamps, got ${info.averageFps}",
                    info.averageFps in 23.0..25.0,
                )
                assertTrue(
                    "Expected the 1s clip retimed to ~24 fps, got ${info.frameCount} frames",
                    info.frameCount in 20..25,
                )
            } finally {
                context.contentResolver.delete(h264Uri, null, null)
                h264.completedTaskId?.let { entryPoint.downloadRepository().delete(it) }
            }

            val hevc = startAndAwait(
                instrumentation = instrumentation,
                repository = entryPoint.mediaTrimRepository(),
                task = task,
                output = output,
                request = MediaTrimRequest(
                    segments = listOf(TrimSegment("nle", 0, 1_000)),
                    project = project,
                    exportOptions = NleExportOptions(
                        width = 48,
                        height = 48,
                        frameRate = 24,
                        videoCodec = NleVideoCodec.HEVC,
                        videoBitrateKbps = 800,
                        audioBitrateKbps = 128,
                    ),
                ),
            )
            assertEquals(hevc.error, MediaTrimPhase.COMPLETED, hevc.phase)
            val hevcUri = Uri.parse(requireNotNull(hevc.outputUri))
            try {
                val info = inspectVideoTrack(context, hevcUri)
                assertEquals("video/hevc", info.mime)
                assertEquals(48, info.width)
                assertEquals(48, info.height)
                assertTrue(
                    "Expected ~24 fps for HEVC, got ${info.averageFps}",
                    info.averageFps in 23.0..25.0,
                )
            } finally {
                context.contentResolver.delete(hevcUri, null, null)
                hevc.completedTaskId?.let { entryPoint.downloadRepository().delete(it) }
            }
        } finally {
            scenario.close()
            input.delete()
        }
    }

    @Test
    fun exportsGifWithCustomSizeColorsAndLoopCount() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val entryPoint = EntryPointAccessors.fromApplication(context, MediaTrimEntryPoint::class.java)
        val input = copyAsset(context, "test.gif")
        val task = fixtureTask(input, MediaKind.GIF)
        val output = task.outputs.single()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val result = startAndAwait(
                instrumentation = instrumentation,
                repository = entryPoint.mediaTrimRepository(),
                task = task,
                output = output,
                request = MediaTrimRequest(
                    segments = listOf(TrimSegment("gif", 0, 400)),
                    exportOptions = NleExportOptions(
                        gifMaxWidth = 16,
                        gifMaxHeight = 16,
                        gifColors = 16,
                        gifLoopMode = NleGifLoopMode.CUSTOM,
                        gifLoopCount = 3,
                    ),
                ),
            )
            assertEquals(result.error, MediaTrimPhase.COMPLETED, result.phase)
            val uri = Uri.parse(requireNotNull(result.outputUri))
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("无法读取自定义参数的 GIF")
                val drawable = GifDrawable(bytes)
                try {
                    assertEquals(16, drawable.intrinsicWidth)
                    assertEquals(16, drawable.intrinsicHeight)
                    assertTrue("Expected animated GIF output", drawable.numberOfFrames >= 2)
                    assertEquals(3, drawable.loopCount)
                } finally {
                    drawable.recycle()
                }
            } finally {
                context.contentResolver.delete(uri, null, null)
                result.completedTaskId?.let { entryPoint.downloadRepository().delete(it) }
            }
        } finally {
            scenario.close()
            input.delete()
        }
    }

    @Test
    fun exportsMultiTrackProjectWithCustomFrameRateAndCanvas() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val entryPoint = EntryPointAccessors.fromApplication(context, MediaTrimEntryPoint::class.java)
        val input = copyAsset(context, "sample.mp4")
        val task = fixtureTask(input, MediaKind.VIDEO)
        val output = task.outputs.single()
        val source = NleMediaSource(
            id = "sample",
            name = input.name,
            uri = output.uri,
            mime = "video/mp4",
            durationMs = 1_000,
            width = 64,
            height = 64,
            hasVideo = true,
            hasAudio = false,
        )
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(
                NleTrack("overlay", NleTrackType.VIDEO, "Video 2"),
                NleTrack("background", NleTrackType.VIDEO, "Video 1"),
            ),
            clips = listOf(
                NleClip("base-clip", "sample", "background", 0, 0, 400),
                NleClip("overlay-clip", "sample", "overlay", 100, 200, 400),
            ),
            canvasItems = listOf(
                MediaCanvasItem(
                    id = "frame-overlay",
                    type = MediaCanvasType.RECTANGLE,
                    startMs = 0,
                    endMs = 400,
                    color = Color.MAGENTA,
                    strokeWidth = 0.08f,
                    x = 0.1f,
                    y = 0.1f,
                    width = 0.8f,
                    height = 0.8f,
                ),
            ),
            width = 64,
            height = 64,
        )
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val result = startAndAwait(
                instrumentation = instrumentation,
                repository = entryPoint.mediaTrimRepository(),
                task = task,
                output = output,
                request = MediaTrimRequest(
                    segments = listOf(TrimSegment("nle", 0, 400)),
                    project = project,
                    exportOptions = NleExportOptions(
                        width = 32,
                        height = 32,
                        frameRate = 24,
                    ),
                ),
            )
            assertEquals(result.error, MediaTrimPhase.COMPLETED, result.phase)
            val uri = Uri.parse(requireNotNull(result.outputUri))
            try {
                val info = inspectVideoTrack(context, uri)
                assertEquals(32, info.width)
                assertEquals(32, info.height)
                assertTrue(
                    "Expected ~24 fps for the multi-track export, got ${info.averageFps}",
                    info.averageFps in 23.0..25.0,
                )
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()
                    assertTrue("Unexpected multi-track duration: $durationMs", durationMs != null && durationMs in 350..500)
                } finally {
                    retriever.release()
                }
            } finally {
                context.contentResolver.delete(uri, null, null)
                result.completedTaskId?.let { entryPoint.downloadRepository().delete(it) }
            }
        } finally {
            scenario.close()
            input.delete()
        }
    }

    @Test
    fun burnsTimedCanvasLayersIntoGifAtLayerBoundaries() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val entryPoint = EntryPointAccessors.fromApplication(context, MediaTrimEntryPoint::class.java)
        val input = copyAsset(context, "test.gif")
        val task = fixtureTask(input, MediaKind.GIF)
        val output = task.outputs.single()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val result = startAndAwait(
                instrumentation = instrumentation,
                repository = entryPoint.mediaTrimRepository(),
                task = task,
                output = output,
                request = MediaTrimRequest(
                    segments = listOf(TrimSegment("gif", 0, 300)),
                    canvasItems = listOf(
                        MediaCanvasItem(
                            id = "frame-overlay",
                            type = MediaCanvasType.RECTANGLE,
                            startMs = 0,
                            endMs = 100,
                            color = Color.MAGENTA,
                            strokeWidth = 0.08f,
                            x = 0.1f,
                            y = 0.1f,
                            width = 0.8f,
                            height = 0.8f,
                        ),
                    ),
                ),
            )
            assertEquals(result.error, MediaTrimPhase.COMPLETED, result.phase)
            val uri = Uri.parse(requireNotNull(result.outputUri))
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("无法读取带画布的 GIF")
                val drawable = GifDrawable(bytes)
                try {
                    assertEquals(3, drawable.numberOfFrames)
                    assertEquals(100, drawable.getFrameDuration(0))
                    assertEquals(100, drawable.getFrameDuration(1))
                    assertEquals(100, drawable.getFrameDuration(2))
                    val first = drawable.seekToFrameAndGet(0)
                    val second = drawable.seekToFrameAndGet(1)
                    assertTrue(
                        "Canvas layer should only affect the first timed GIF frame",
                        magentaPixelCount(first) > magentaPixelCount(second) + 5,
                    )
                } finally {
                    drawable.recycle()
                }
            } finally {
                context.contentResolver.delete(uri, null, null)
                result.completedTaskId?.let { entryPoint.downloadRepository().delete(it) }
            }
        } finally {
            scenario.close()
            input.delete()
        }
    }

    @Test
    fun compositionPreservesOrderClippingDurationAndSpeed() {
        val uri = Uri.parse("content://media/external/video/media/1")
        val composition = mediaTrimComposition(
            uri = uri,
            segments = listOf(
                TrimSegment("first", 100, 300),
                TrimSegment("second", 500, 800, speed = 2f),
            ),
            sourceDurationMs = 1_000,
        )
        val sequence = composition.sequences.single()
        assertEquals(2, sequence.editedMediaItems.size)
        assertTrue(sequence.trackTypes.contains(C.TRACK_TYPE_AUDIO))
        assertTrue(sequence.trackTypes.contains(C.TRACK_TYPE_VIDEO))
        val first = sequence.editedMediaItems[0]
        val second = sequence.editedMediaItems[1]
        assertEquals(100L, first.mediaItem.clippingConfiguration.startPositionMs)
        assertEquals(300L, first.mediaItem.clippingConfiguration.endPositionMs)
        assertEquals(500L, second.mediaItem.clippingConfiguration.startPositionMs)
        assertEquals(800L, second.mediaItem.clippingConfiguration.endPositionMs)
        assertEquals(1_000_000L, second.durationUs)
        assertEquals(2f, second.speedProvider.getSpeed(0L))
        assertEquals(C.TIME_UNSET, second.speedProvider.getNextSpeedChangeTimeUs(0L))
        assertTrue(second.speedParameters.shouldMaintainPitch)
    }

    @Test
    fun timelineMappingSplitAndMoveRespectSegmentSpeed() {
        val segments = listOf(
            TrimSegment("first", 0, 400, speed = 2f),
            TrimSegment("second", 400, 1_000),
        )
        assertEquals(800L, segments.totalOutputDurationMs())
        assertEquals(200L, trimTimelinePositionAt(segments, 100L)?.sourcePositionMs)
        assertEquals(400L, trimTimelinePositionAt(segments, 200L)?.sourcePositionMs)
        val split = requireNotNull(segments.splitAtSourcePosition("second", 700L))
        assertEquals(listOf("second-a", "second-b"), split.drop(1).map { it.id })
        assertEquals(listOf("second", "first"), segments.moved("second", 0).map { it.id })
        assertEquals(null, segments.firstUncoveredTrimRange(1_000))
        assertEquals(0L to 400L, segments.drop(1).firstUncoveredTrimRange(1_000))
    }

    @Test
    fun outputNamesAreSanitizedAndIncrementExistingSuffixes() {
        val existing = setOf("My Video_edit_01.mp4", "MY VIDEO_EDIT_02.MP4")
        assertEquals(
            "My Video_edit_03.mp4",
            mediaTrimOutputFileName("My Video.mkv", "mp4", MediaTrimExportKind.EDIT, existing),
        )
        assertEquals(
            "My Video_clip_01.mp4",
            mediaTrimOutputFileName("My Video.mkv", "mp4", MediaTrimExportKind.CLIP, existing),
        )
        assertEquals(
            "a_b_edit_01.gif",
            mediaTrimOutputFileName("a/b.gif", "gif", MediaTrimExportKind.EDIT, emptySet()),
        )
        val longName = mediaTrimOutputFileName("${"汉".repeat(200)}.mp4", "mp4", MediaTrimExportKind.EDIT, emptySet())
        assertTrue(longName.toByteArray(Charsets.UTF_8).size <= 255)
        assertFalse(longName.endsWith("\uFFFD"))
    }

    private data class VideoTrackInfo(
        val mime: String,
        val width: Int,
        val height: Int,
        val frameRate: Int,
        val frameCount: Int,
        val averageFps: Double,
    )

    private fun inspectVideoTrack(context: Context, uri: Uri): VideoTrackInfo {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (!mime.startsWith("video/")) continue
                extractor.selectTrack(index)
                var frameCount = 0
                var firstSampleTimeUs = -1L
                var lastSampleTimeUs = -1L
                val buffer = java.nio.ByteBuffer.allocate(2 * 1024 * 1024)
                while (extractor.readSampleData(buffer, 0) >= 0) {
                    val sampleTimeUs = extractor.sampleTime
                    if (firstSampleTimeUs < 0) firstSampleTimeUs = sampleTimeUs
                    lastSampleTimeUs = sampleTimeUs
                    frameCount++
                    extractor.advance()
                }
                val averageFps = if (frameCount > 1 && lastSampleTimeUs > firstSampleTimeUs) {
                    (frameCount - 1) * 1_000_000.0 / (lastSampleTimeUs - firstSampleTimeUs)
                } else {
                    0.0
                }
                return VideoTrackInfo(
                    mime = mime,
                    width = format.getInteger(MediaFormat.KEY_WIDTH),
                    height = format.getInteger(MediaFormat.KEY_HEIGHT),
                    frameRate = if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        format.getInteger(MediaFormat.KEY_FRAME_RATE)
                    } else {
                        0
                    },
                    frameCount = frameCount,
                    averageFps = averageFps,
                )
            }
        } finally {
            extractor.release()
        }
        error("No video track found in $uri")
    }

    private suspend fun startAndAwait(
        instrumentation: Instrumentation,
        repository: MediaTrimRepository,
        task: DownloadTask,
        output: DownloadOutput,
        request: MediaTrimRequest,
    ): MediaTrimExportState {
        instrumentation.runOnMainSync {
            repository.start(task, output, request)
        }
        return withTimeout(90_000) {
            repository.state.first { state ->
                state.phase in setOf(
                    MediaTrimPhase.COMPLETED,
                    MediaTrimPhase.ERROR,
                    MediaTrimPhase.CANCELLED,
                )
            }
        }
    }

    private fun averagePixelDifference(first: Bitmap, second: Bitmap): Double {
        require(first.width == second.width && first.height == second.height)
        var total = 0L
        var count = 0
        var y = 0
        while (y < first.height) {
            var x = 0
            while (x < first.width) {
                val a = first.getPixel(x, y)
                val b = second.getPixel(x, y)
                total += abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF))
                total += abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF))
                total += abs((a and 0xFF) - (b and 0xFF))
                count += 3
                x += 4
            }
            y += 4
        }
        return total.toDouble() / count
    }

    private fun magentaPixelCount(bitmap: Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count { pixel ->
            val red = pixel shr 16 and 0xFF
            val green = pixel shr 8 and 0xFF
            val blue = pixel and 0xFF
            red > 180 && blue > 180 && green < 100
        }
    }

    private fun copyAsset(context: Context, name: String): File {
        val destination = File.createTempFile("media-trim-test-", ".${name.substringAfterLast('.')}", context.cacheDir)
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        return destination
    }

    private fun fixtureTask(input: File, kind: MediaKind): DownloadTask {
        val uri = Uri.fromFile(input).toString()
        val output = DownloadOutput(input.name, uri)
        return DownloadTask(
            id = UUID.randomUUID().toString(),
            request = DownloadRequest(
                url = uri,
                title = "Trim fixture",
                formatSelector = "direct",
                formatLabel = "Fixture",
                mediaKind = kind,
            ),
            status = DownloadStatus.COMPLETED,
            outputName = output.name,
            outputUri = output.uri,
            outputs = listOf(output),
            createdAtEpochMs = System.currentTimeMillis(),
            completedAtEpochMs = System.currentTimeMillis(),
        )
    }
}
