package com.himalayandash.app.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.view.Surface
import kotlin.concurrent.thread

/**
 * Hardware H.264 Baseline L4.1 encoder configured specifically for the Himalayan 450 Tripper Dash:
 * 528x304 (526x300 aligned to 16), 400 kbps ceiling, 1-second IDR interval.
 */
class H264DashEncoder(
    val width: Int = DASH_WIDTH,
    val height: Int = DASH_HEIGHT,
    private val fpsHint: Int = 4,
    private val bitrateBps: Int = 400_000,
    private val onEncodedNal: (annexB: ByteArray, isKeyFrame: Boolean, ptsMs: Long) -> Unit,
    private val onLog: (String) -> Unit,
) {
    companion object {
        const val DASH_WIDTH = 528
        const val DASH_HEIGHT = 304
        private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
    }

    private var codec: MediaCodec? = null
    private var outputThread: Thread? = null

    @Volatile
    private var running = false

    var inputSurface: Surface? = null
        private set

    fun start(): Surface {
        stop()
        val format = MediaFormat.createVideoFormat(MIME, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, fpsHint)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel41)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            setInteger(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 900_000)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_OPERATING_RATE, fpsHint)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setInteger(MediaFormat.KEY_LATENCY, 1)
            }
        }

        var candidate: MediaCodec? = null
        val enc = try {
            MediaCodec.createEncoderByType(MIME).also { candidate = it }.apply {
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
        } catch (_: Exception) {
            runCatching { candidate?.release() }
            // Fallback without strict CBR/profile constraints on picky chipsets
            val fallbackFormat = MediaFormat.createVideoFormat(MIME, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                setInteger(MediaFormat.KEY_FRAME_RATE, fpsHint)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            MediaCodec.createEncoderByType(MIME).apply {
                configure(fallbackFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
        }

        val surface = enc.createInputSurface()
        enc.start()
        codec = enc
        inputSurface = surface
        running = true

        outputThread = thread(name = "DashEncoderOut", isDaemon = true) {
            drainLoop(enc)
        }
        onLog("Encoder: started ${width}x$height @ ${fpsHint}fps, ${bitrateBps / 1000}kbps")
        return surface
    }

    fun requestKeyFrame() {
        val enc = codec ?: return
        runCatching {
            enc.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        }
    }

    fun stop() {
        running = false
        runCatching { codec?.signalEndOfInputStream() }
        outputThread?.join(500)
        outputThread = null
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { inputSurface?.release() }
        inputSurface = null
    }

    private fun drainLoop(enc: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val idx = try {
                enc.dequeueOutputBuffer(info, 25_000)
            } catch (_: Exception) {
                break
            }
            if (idx >= 0) {
                try {
                    val buf = enc.getOutputBuffer(idx)
                    if (buf != null && info.size > 0) {
                        val data = ByteArray(info.size)
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        buf.get(data)
                        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val isKey = !isConfig && (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                        onEncodedNal(data, isKey, info.presentationTimeUs / 1000L)
                    }
                } finally {
                    runCatching { enc.releaseOutputBuffer(idx, false) }
                }
            }
        }
    }
}
