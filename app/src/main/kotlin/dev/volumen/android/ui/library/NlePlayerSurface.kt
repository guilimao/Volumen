@file:androidx.annotation.OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.media3.common.util.ExperimentalApi::class,
)

package dev.volumen.android.ui.library

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.Size
import androidx.media3.transformer.CompositionPlayer

/**
 * Shared video preview surface.
 *
 * CompositionPlayer only accepts Surface output, so PlayerView's built-in TextureView mode is not
 * usable. Single-sequence playback uses a [TextureView] whose Surface is handed to
 * `CompositionPlayer.setVideoSurface`; the view lives in the normal view hierarchy so its last
 * frame scales with the preview pane when Compose resizes or rotates it.
 *
 * Multi-sequence playback runs through [androidx.media3.effect.DefaultGlFrameProcessor]. That
 * path writes frames through a `SurfaceHolderFrameWriter`, which is only populated by
 * `setVideoSurfaceView`/`setVideoSurfaceHolder` — passing a raw Surface leaves the writer empty
 * and the preview stays black. For that path we therefore use a [SurfaceView] and
 * `setVideoSurfaceView`.
 */
@Composable
internal fun NlePlayerSurface(
    player: CompositionPlayer?,
    modifier: Modifier = Modifier,
    useSurfaceView: Boolean = false,
) {
    key(useSurfaceView) {
        if (useSurfaceView) {
            AndroidView(
                modifier = modifier,
                factory = { context -> NleVideoSurfaceView(context) },
                update = { view -> view.bindPlayer(player) },
                onRelease = { view -> view.bindPlayer(null) },
            )
        } else {
            AndroidView(
                modifier = modifier,
                factory = { context -> NleVideoTextureView(context) },
                update = { view -> view.bindPlayer(player) },
                onRelease = { view -> view.bindPlayer(null) },
            )
        }
    }
}

private class NleVideoTextureView(context: Context) :
    TextureView(context),
    TextureView.SurfaceTextureListener {

    private var player: CompositionPlayer? = null
    private var surface: Surface? = null
    private var surfaceBound = false
    private var boundWidth = 0
    private var boundHeight = 0

    init {
        isOpaque = true
        surfaceTextureListener = this
    }

    fun bindPlayer(newPlayer: CompositionPlayer?) {
        if (player !== newPlayer) {
            player?.let { old -> runCatching { old.clearVideoSurface() } }
            player = newPlayer
            surfaceBound = false
        }
        bindSurfaceIfReady()
    }

    private fun bindSurfaceIfReady() {
        val currentPlayer = player ?: return
        val currentSurface = surface?.takeIf { it.isValid } ?: return
        val width = width.takeIf { it > 0 } ?: boundWidth
        val height = height.takeIf { it > 0 } ?: boundHeight
        if (width <= 0 || height <= 0) return
        if (surfaceBound && boundWidth == width && boundHeight == height) return
        runCatching {
            currentPlayer.setVideoSurface(currentSurface, Size(width, height))
            surfaceBound = true
            boundWidth = width
            boundHeight = height
        }
    }

    override fun onSurfaceTextureAvailable(
        surfaceTexture: SurfaceTexture,
        width: Int,
        height: Int,
    ) {
        surfaceTexture.setDefaultBufferSize(width.coerceAtLeast(1), height.coerceAtLeast(1))
        surface?.release()
        surface = Surface(surfaceTexture)
        surfaceBound = false
        boundWidth = width
        boundHeight = height
        bindSurfaceIfReady()
    }

    override fun onSurfaceTextureSizeChanged(
        surfaceTexture: SurfaceTexture,
        width: Int,
        height: Int,
    ) {
        surfaceTexture.setDefaultBufferSize(width.coerceAtLeast(1), height.coerceAtLeast(1))
        boundWidth = width
        boundHeight = height
        surfaceBound = false
        bindSurfaceIfReady()
    }

    override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
        player?.let { current -> runCatching { current.clearVideoSurface() } }
        surface?.release()
        surface = null
        surfaceBound = false
        return true
    }

    override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) = Unit

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindSurfaceIfReady()
    }

    override fun onDetachedFromWindow() {
        player?.let { current -> runCatching { current.clearVideoSurface() } }
        surfaceBound = false
        super.onDetachedFromWindow()
    }
}

private class NleVideoSurfaceView(context: Context) :
    SurfaceView(context),
    SurfaceHolder.Callback {

    private var player: CompositionPlayer? = null
    private var boundPlayer: CompositionPlayer? = null

    init {
        holder.addCallback(this)
    }

    fun bindPlayer(newPlayer: CompositionPlayer?) {
        if (player !== newPlayer) {
            player?.let { old -> runCatching { old.clearVideoSurfaceView(this) } }
            player = newPlayer
            boundPlayer = null
        }
        bindSurfaceIfReady()
    }

    private fun bindSurfaceIfReady() {
        val currentPlayer = player ?: return
        // Bind once per player. SurfaceHolderFrameWriter registers its own SurfaceHolder callback
        // and drives ImageWriter sizing from there; re-binding on every surfaceChanged would make
        // the writer reset its surface in a tight loop (setFixedSize -> surfaceChanged -> rebind).
        if (boundPlayer === currentPlayer) return
        if (!holder.surface.isValid) return
        runCatching {
            currentPlayer.setVideoSurfaceView(this)
            boundPlayer = currentPlayer
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        bindSurfaceIfReady()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        player?.let { current -> runCatching { current.clearVideoSurfaceView(this) } }
        boundPlayer = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindSurfaceIfReady()
    }

    override fun onDetachedFromWindow() {
        player?.let { current -> runCatching { current.clearVideoSurfaceView(this) } }
        boundPlayer = null
        super.onDetachedFromWindow()
    }
}
