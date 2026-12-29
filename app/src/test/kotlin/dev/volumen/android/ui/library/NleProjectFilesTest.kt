package dev.volumen.android.ui.library

import dev.volumen.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NleProjectFilesTest {
    @Test
    fun projectFileStemSanitizesUnsafeCharacters() {
        assertEquals("我的_剪辑_项目", nleProjectFileStem("  我的/剪辑:项目  "))
        assertEquals("未命名项目", nleProjectFileStem("   "))
        assertEquals("未命名项目", nleProjectFileStem("..."))
        assertEquals(60, nleProjectFileStem("a".repeat(100)).length)
    }

    @Test
    fun projectFileNameUsesShortIdAndExtension() {
        assertEquals(
            "旅行剪辑-12345678.volumen.json",
            nleProjectFileName("旅行剪辑", "12345678-90ab-cdef-1234-567890abcdef"),
        )
    }

    @Test
    fun projectFilesLiveUnderTheSaveFolder() {
        assertEquals("Download/Volumen/Projects/", nleProjectRelativePath("Volumen"))
        assertEquals("Download/My Clips/Projects/", nleProjectRelativePath("My Clips"))
    }

    @Test
    fun exportOptionsDefaultToAutomaticProjectDimensions() {
        val normalized = NleExportOptions().normalized(1920, 1080)
        assertEquals(0, normalized.width)
        assertEquals(0, normalized.height)
        assertEquals(0, normalized.frameRate)
        assertEquals(192, normalized.audioBitrateKbps)
        assertEquals(NleVideoCodec.H264, normalized.videoCodec)
        assertEquals(256, normalized.gifColors)
    }

    @Test
    fun exportOptionsDeriveMissingDimensionFromProjectAspect() {
        val widthOnly = NleExportOptions(width = 1280).normalized(1920, 1080)
        assertEquals(1280, widthOnly.width)
        assertEquals(720, widthOnly.height)

        val heightOnly = NleExportOptions(height = 480).normalized(1920, 1080)
        assertEquals(852, heightOnly.width)
        assertEquals(480, heightOnly.height)
    }

    @Test
    fun exportOptionsRoundDimensionsToEvenAndClampRanges() {
        val normalized = NleExportOptions(
            width = 1001,
            height = 563,
            frameRate = 5,
            videoBitrateKbps = 100,
            audioBitrateKbps = 10_000,
            gifMaxWidth = 5,
            gifMaxHeight = 9_999,
            gifColors = 999,
            gifLoopCount = 0,
        ).normalized(1920, 1080)
        assertEquals(1000, normalized.width)
        assertEquals(562, normalized.height)
        assertEquals(12, normalized.frameRate)
        assertEquals(500, normalized.videoBitrateKbps)
        assertEquals(512, normalized.audioBitrateKbps)
        assertEquals(32, normalized.gifMaxWidth)
        assertEquals(4096, normalized.gifMaxHeight)
        assertEquals(256, normalized.gifColors)
        assertEquals(1, normalized.gifLoopCount)
    }

    @Test
    fun exportOptionsClampFrameRateAndBitrateUpperBounds() {
        val normalized = NleExportOptions(
            width = 9_999,
            height = 9_999,
            frameRate = 240,
            videoBitrateKbps = 500_000,
            audioBitrateKbps = 1_000,
            gifColors = 1,
            gifLoopCount = 500,
        ).normalized(1920, 1080)
        assertEquals(7680, normalized.width)
        assertEquals(7680, normalized.height)
        assertEquals(120, normalized.frameRate)
        assertEquals(100_000, normalized.videoBitrateKbps)
        assertEquals(512, normalized.audioBitrateKbps)
        assertEquals(2, normalized.gifColors)
        assertEquals(100, normalized.gifLoopCount)
    }

    @Test
    fun projectDocumentRoundTripsThroughJson() {
        val source = NleMediaSource(
            id = "src-1",
            name = "旅行.mp4",
            uri = "content://media/external/video/media/1",
            mime = "video/mp4",
            durationMs = 12_000L,
            width = 1920,
            height = 1080,
            hasVideo = true,
            hasAudio = true,
            channelCount = 2,
        )
        val project = nleProjectForSource(source).copy(
            canvasItems = listOf(
                MediaCanvasItem(
                    id = "text-1",
                    type = MediaCanvasType.TEXT,
                    startMs = 1_000L,
                    endMs = 4_000L,
                    color = 0xFFFF0000.toInt(),
                    x = 0.2f,
                    y = 0.3f,
                    width = 0.5f,
                    height = 0.1f,
                    text = "你好",
                ),
                MediaCanvasItem(
                    id = "stroke-1",
                    type = MediaCanvasType.STROKE,
                    startMs = 0L,
                    endMs = 2_000L,
                    points = listOf(CanvasPoint(0.1f, 0.2f), CanvasPoint(0.3f, 0.4f)),
                    strokeWidth = 0.01f,
                ),
            ),
        )
        val document = NleProjectDocument(
            id = "project-1",
            name = "旅行剪辑",
            createdAtEpochMs = 1_000L,
            updatedAtEpochMs = 2_000L,
            kind = "GIF",
            project = project,
            exportOptions = NleExportOptions(
                width = 1280,
                height = 720,
                frameRate = 30,
                videoCodec = NleVideoCodec.HEVC,
                videoBitrateKbps = 8_000,
                audioBitrateKbps = 128,
                gifMaxWidth = 480,
                gifLoopMode = NleGifLoopMode.CUSTOM,
                gifLoopCount = 3,
            ),
            playheadTimelineMs = 3_500L,
            timelineZoom = 0.12f,
            timelineCenterMs = 2_500L,
            editorMode = NleEditorMode.CANVAS,
        )

        val encoded = encodeNleProjectDocument(document)
        val decoded = decodeNleProjectDocument(encoded)

        assertEquals(document, decoded)
        assertEquals(MediaKind.GIF, decoded.mediaKind)
        assertEquals(2, decoded.project.canvasItems.size)
        assertEquals("你好", decoded.project.canvasItems.first().text)
        assertEquals(2, decoded.project.canvasItems.last().points.size)
        assertEquals(NleEditorMode.CANVAS, decoded.editorMode)
        assertEquals(NleVideoCodec.HEVC, decoded.exportOptions.videoCodec)
    }

    @Test
    fun projectDocumentRoundTripsKeyframesCanvasTracksAndMediaFlags() {
        val source = NleMediaSource(
            id = "src-1",
            name = "clip.mp4",
            uri = "content://media/external/video/media/1",
            mime = "video/mp4",
            durationMs = 5_000L,
            width = 1920,
            height = 1080,
            hasVideo = true,
            hasAudio = true,
            channelCount = 2,
        )
        val videoTrack = NleTrack("track-video", NleTrackType.VIDEO, "Video")
        val audioTrack = NleTrack("track-audio", NleTrackType.AUDIO, "Audio")
        val canvasTrack = NleTrack("track-canvas-2", NleTrackType.CANVAS, "画布 2")
        val videoClip = NleClip(
            id = "clip-video",
            sourceId = source.id,
            trackId = videoTrack.id,
            timelineStartMs = 0L,
            sourceStartMs = 0L,
            sourceEndMs = 5_000L,
            reversed = true,
            videoTransform = NleTransform(0.1f, 0.2f, 0.6f, 0.7f),
            keyframes = listOf(
                NleClipKeyframe(0L, NleTransform(0.1f, 0.2f, 0.6f, 0.7f)),
                NleClipKeyframe(2_000L, NleTransform(0.3f, 0.1f, 0.4f, 0.5f)),
            ),
        )
        val audioClip = NleClip(
            id = "clip-audio",
            sourceId = source.id,
            trackId = audioTrack.id,
            timelineStartMs = 0L,
            sourceStartMs = 0L,
            sourceEndMs = 5_000L,
            videoEnabled = false,
            audioEnabled = true,
            reversed = true,
            pitch = 1.25f,
        )
        val curve = MediaCanvasItem(
            id = "curve",
            type = MediaCanvasType.CURVE,
            startMs = 0L,
            endMs = 4_000L,
            x = 0.1f,
            y = 0.1f,
            width = 0.5f,
            height = 0.4f,
            trackId = canvasTrack.id,
            keyframes = listOf(
                NleCanvasKeyframe(0L, NleTransform(0.1f, 0.1f, 0.5f, 0.4f)),
                NleCanvasKeyframe(1_000L, NleTransform(0.2f, 0.2f, 0.3f, 0.3f)),
            ),
        )
        val stroke = MediaCanvasItem(
            id = "stroke",
            type = MediaCanvasType.STROKE,
            startMs = 0L,
            endMs = 2_000L,
            points = listOf(CanvasPoint(0.1f, 0.2f), CanvasPoint(0.3f, 0.4f)),
            additionalStrokes = listOf(
                listOf(CanvasPoint(0.5f, 0.6f), CanvasPoint(0.7f, 0.8f)),
            ),
            trackId = canvasTrack.id,
        )
        val project = NleProject(
            sources = listOf(source),
            tracks = listOf(videoTrack, canvasTrack, audioTrack),
            clips = listOf(videoClip, audioClip),
            canvasItems = listOf(curve, stroke),
            width = 1920,
            height = 1080,
        )
        val document = NleProjectDocument(
            id = "project-3",
            name = "新字段",
            createdAtEpochMs = 1L,
            updatedAtEpochMs = 2L,
            project = project,
        )

        val decoded = decodeNleProjectDocument(encodeNleProjectDocument(document))

        assertEquals(document, decoded)
        val decodedProject = decoded.project
        assertEquals(listOf(videoTrack, canvasTrack, audioTrack), decodedProject.tracks)
        assertEquals(videoClip, decodedProject.clip(videoClip.id))
        assertEquals(audioClip, decodedProject.clip(audioClip.id))
        assertEquals(listOf(curve, stroke), decodedProject.canvasItems)
        assertEquals(1, decodedProject.canvasTracks().size)
        assertEquals(2, decodedProject.canvasItemsForTrack(canvasTrack.id).size)
        assertEquals(2, decodedProject.clip(videoClip.id)!!.keyframes.size)
        assertEquals(2, decodedProject.canvasItems.first().keyframes.size)
        assertEquals(2, decodedProject.canvasItems.last().strokePaths.size)
    }

    @Test
    fun projectDocumentIgnoresUnknownFieldsAndUnknownKindFallsBackToVideo() {
        val document = NleProjectDocument(
            id = "project-2",
            name = "旧项目",
            createdAtEpochMs = 1L,
            updatedAtEpochMs = 2L,
            kind = "FUTURE_KIND",
            project = nleProjectForSource(
                NleMediaSource(
                    id = "src",
                    name = "a.mp4",
                    uri = "content://a",
                    mime = "video/mp4",
                    durationMs = 1_000L,
                    hasVideo = true,
                    hasAudio = false,
                ),
            ),
        )
        val encoded = encodeNleProjectDocument(document)
        val withExtra = encoded.dropLast(1) + ",\"futureField\":{\"x\":1}}"
        val decoded = decodeNleProjectDocument(withExtra)
        assertEquals("旧项目", decoded.name)
        assertEquals(MediaKind.VIDEO, decoded.mediaKind)
    }

    @Test
    fun unknownEnumValuesFallBackToDefaults() {
        val document = NleProjectDocument(
            id = "project-3",
            name = "未来项目",
            createdAtEpochMs = 1L,
            updatedAtEpochMs = 2L,
            project = nleProjectForSource(
                NleMediaSource(
                    id = "src",
                    name = "a.mp4",
                    uri = "content://a",
                    mime = "video/mp4",
                    durationMs = 1_000L,
                    hasVideo = true,
                    hasAudio = false,
                ),
            ),
        )
        val encoded = encodeNleProjectDocument(document)
        val future = encoded
            .replace("\"editorMode\":\"EDIT\"", "\"editorMode\":\"FUTURE_MODE\"")
            .replace("\"videoCodec\":\"H264\"", "\"videoCodec\":\"AV1\"")
            .replace("\"gifLoopMode\":\"INFINITE\"", "\"gifLoopMode\":\"PING_PONG\"")
        val decoded = decodeNleProjectDocument(future)
        assertEquals(NleEditorMode.EDIT, decoded.editorMode)
        assertEquals(NleVideoCodec.H264, decoded.exportOptions.videoCodec)
        assertEquals(NleGifLoopMode.INFINITE, decoded.exportOptions.gifLoopMode)
    }
}
