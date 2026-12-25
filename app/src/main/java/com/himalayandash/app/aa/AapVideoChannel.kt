package com.himalayandash.app.aa

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.nio.ByteBuffer

/**
 * Reassembles fragmented AAP video messages and decodes Android Auto's 800x480 H.264 stream
 * directly onto [GlRoundCompositor]'s input [Surface].
 */
class AapVideoChannel(
    private val outputSurface: Surface,
    private val onCorrupted: () -> Unit,
    private val onLog: (String) -> Unit,
) {
    companion object {
        private const val VIDEO_WIDTH = 800
        private const val VIDEO_HEIGHT = 480
        private const val MAX_FRAME_BYTES = 1_048_576
        private const val FLAG_FIRST = 0x01
        private const val FLAG_LAST = 0x02
    }

    private val assembly = ByteBuffer.allocate(MAX_FRAME_BYTES)
    private var decoder: MediaCodec? = null
    private var assembling = false

    fun start() {
        stop()
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, VIDEO_WIDTH, VIDEO_HEIGHT)
        decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
            configure(format, outputSurface, null, 0)
            start()
        }
        onLog("AA Decoder: H.264 ${VIDEO_WIDTH}x$VIDEO_HEIGHT ready")
    }

    fun stop() {
        assembling = false
        assembly.clear()
        runCatching { decoder?.stop() }
        runCatching { decoder?.release() }
        decoder = null
    }

    /**
     * Handles a decrypted video-channel message.
     * Returns true if consumed as video data/config (caller should send Media.Ack).
     */
    fun onMessage(flags: Int, plain: ByteArray): Boolean {
            val isFirst = (flags and FLAG_FIRST) != 0
            val isLast = (flags and FLAG_LAST) != 0

            if (isFirst) {
                if (plain.size < 2) return false
                val msgType = ((plain[0].toInt() and 0xFF) shl 8) or (plain[1].toInt() and 0xFF)
                if (msgType != 0 && msgType != 1) return false // Control message on video channel

                val isConfig = msgType == 1
                val payloadOffset = if (msgType == 0) 10 else 2
                if (plain.size <= payloadOffset) return true

                if (isLast) {
                    decodeUnit(plain, payloadOffset, plain.size - payloadOffset, isConfig)
                    assembling = false
                } else {
                    assembly.clear()
                    if (assembly.remaining() >= plain.size - payloadOffset) {
                        assembly.put(plain, payloadOffset, plain.size - payloadOffset)
                        assembling = true
                    } else {
                        assembling = false
                        onCorrupted()
                    }
                }
                return true
            }

            // Continuation fragment
            if (!assembling) return true
            if (assembly.remaining() < plain.size) {
                assembling = false
                onCorrupted()
                return true
            }
            assembly.put(plain, 0, plain.size)
            if (isLast) {
                assembling = false
                decodeUnit(assembly.array(), 0, assembly.position(), isCodecConfig = false)
            }
            return true
    }

    private fun decodeUnit(buf: ByteArray, offset: Int, length: Int, isCodecConfig: Boolean) {
        val dec = decoder ?: return
        try {
            val inIdx = dec.dequeueInputBuffer(15_000)
            if (inIdx >= 0) {
                val inputBuf = dec.getInputBuffer(inIdx)
                if (inputBuf != null) {
                    inputBuf.clear()
                    inputBuf.put(buf, offset, length)
                    val flags = if (isCodecConfig) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
                    dec.queueInputBuffer(inIdx, 0, length, System.nanoTime() / 1000L, flags)
                }
            } else {
                onCorrupted()
            }

            val info = MediaCodec.BufferInfo()
            var outIdx = dec.dequeueOutputBuffer(info, 0)
            while (outIdx >= 0) {
                dec.releaseOutputBuffer(outIdx, true)
                outIdx = dec.dequeueOutputBuffer(info, 0)
            }
        } catch (e: Exception) {
            onLog("AA Decoder error: ${e.message}")
            onCorrupted()
        }
    }
}
