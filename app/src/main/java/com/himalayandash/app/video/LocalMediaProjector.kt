package com.himalayandash.app.video

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Projects a user-selected Image or looping Video URI onto [GlRoundCompositor]'s input [Surface].
 */
class LocalMediaProjector(
    private val context: Context,
    private val scope: CoroutineScope,
    private val targetSurface: Surface,
    private val compositor: GlRoundCompositor,
    private val onLog: (String) -> Unit,
) {
    private var mediaPlayer: MediaPlayer? = null
    private var imageJob: Job? = null

    fun startImage(uri: Uri) {
        stop()
        imageJob = scope.launch(Dispatchers.IO) {
            try {
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val maxDim = 1024
                    val w = info.size.width
                    val h = info.size.height
                    if (w > maxDim || h > maxDim) {
                        val scale = maxDim.toFloat() / maxOf(w, h)
                        decoder.setTargetSize(
                            (w * scale).toInt().coerceAtLeast(1),
                            (h * scale).toInt().coerceAtLeast(1),
                        )
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                compositor.updateSourceSize(bitmap.width, bitmap.height)
                delay(80)

                try {
                    val drawOnce = {
                        val canvas: Canvas = targetSurface.lockCanvas(null)
                        try {
                            canvas.drawColor(Color.BLACK)
                            val dst = Rect(0, 0, canvas.width, canvas.height)
                            canvas.drawBitmap(bitmap, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
                        } finally {
                            targetSurface.unlockCanvasAndPost(canvas)
                        }
                    }
                    drawOnce()
                    delay(200)
                    drawOnce()
                    onLog("Media: projecting image (${bitmap.width}x${bitmap.height})")
                } finally {
                    bitmap.recycle()
                }
            } catch (e: Exception) {
                onLog("Media image error: ${e.message}")
            }
        }
    }

    fun startVideo(uri: Uri, muteAudio: Boolean = true) {
        stop()
        try {
            val player = MediaPlayer().apply {
                setDataSource(context, uri)
                isLooping = true
                if (muteAudio) setVolume(0f, 0f)
                setSurface(targetSurface)
                setOnVideoSizeChangedListener { _, width, height ->
                    if (width > 0 && height > 0) {
                        compositor.updateSourceSize(width, height)
                        onLog("Media: video size ${width}x$height")
                    }
                }
                setOnPreparedListener { mp ->
                    if (mp.videoWidth > 0 && mp.videoHeight > 0) {
                        compositor.updateSourceSize(mp.videoWidth, mp.videoHeight)
                    }
                    mp.start()
                    onLog("Media: playing video loop")
                }
                setOnErrorListener { _, what, extra ->
                    onLog("Media video error ($what / $extra)")
                    true
                }
                prepareAsync()
            }
            mediaPlayer = player
        } catch (e: Exception) {
            onLog("Media video failed: ${e.message}")
        }
    }

    fun stop() {
        imageJob?.cancel()
        imageJob = null
        val mp = mediaPlayer
        mediaPlayer = null
        if (mp != null) {
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.release() }
        }
    }
}
