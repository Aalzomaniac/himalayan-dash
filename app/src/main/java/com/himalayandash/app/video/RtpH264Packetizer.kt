package com.himalayandash.app.video

import java.util.Random

/**
 * RFC 6184 H.264 RTP packetizer tuned for the Himalayan 450 Tripper Dash:
 * - Single NAL or FU-A fragmentation (no STAP-A)
 * - Max payload 1380 bytes to avoid IP fragmentation on 192.168.1.x
 * - 90 kHz RTP clock, PT = 96
 */
class RtpH264Packetizer(
    private val onPacket: (ByteArray) -> Unit,
) {
    companion object {
        private const val MAX_PAYLOAD = 1380
        private const val PAYLOAD_TYPE = 96
    }

    private val rng = Random()
    private var seq = rng.nextInt(0xFFFF)
    private val ssrc = rng.nextInt()
    private val tsBase = rng.nextInt().toLong() and 0xFFFFFFFFL

    fun packetize(nal: ByteArray, endOfAu: Boolean, ptsMs: Long) {
        if (nal.isEmpty()) return
        val timestamp = (tsBase + ptsMs * 90L) and 0xFFFFFFFFL
        if (nal.size <= MAX_PAYLOAD) {
            emit(nal, marker = endOfAu, ts = timestamp)
        } else {
            fragmentFuA(nal, endOfAu, timestamp)
        }
    }

    private fun fragmentFuA(nal: ByteArray, endOfAu: Boolean, ts: Long) {
        val nalType = nal[0].toInt() and 0x1F
        val fuIndicator = ((nal[0].toInt() and 0xE0) or 28).toByte()
        var offset = 1
        var isFirst = true

        while (offset < nal.size) {
            val remaining = nal.size - offset
            val chunkLen = minOf(MAX_PAYLOAD - 2, remaining)
            val isLast = chunkLen >= remaining
            val fuHeader = ((if (isFirst) 0x80 else 0) or (if (isLast) 0x40 else 0) or nalType).toByte()

            val payload = ByteArray(2 + chunkLen)
            payload[0] = fuIndicator
            payload[1] = fuHeader
            nal.copyInto(payload, 2, offset, offset + chunkLen)

            emit(payload, marker = isLast && endOfAu, ts = ts)
            offset += chunkLen
            isFirst = false
        }
    }

    private fun emit(payload: ByteArray, marker: Boolean, ts: Long) {
        val pkt = ByteArray(12 + payload.size)
        pkt[0] = 0x80.toByte()
        pkt[1] = ((if (marker) 0x80 else 0x00) or (PAYLOAD_TYPE and 0x7F)).toByte()
        pkt[2] = ((seq ushr 8) and 0xFF).toByte()
        pkt[3] = (seq and 0xFF).toByte()
        pkt[4] = ((ts ushr 24) and 0xFF).toByte()
        pkt[5] = ((ts ushr 16) and 0xFF).toByte()
        pkt[6] = ((ts ushr 8) and 0xFF).toByte()
        pkt[7] = (ts and 0xFF).toByte()

        val s = ssrc.toLong() and 0xFFFFFFFFL
        pkt[8] = ((s ushr 24) and 0xFF).toByte()
        pkt[9] = ((s ushr 16) and 0xFF).toByte()
        pkt[10] = ((s ushr 8) and 0xFF).toByte()
        pkt[11] = (s and 0xFF).toByte()

        payload.copyInto(pkt, 12)
        seq = (seq + 1) and 0xFFFF
        onPacket(pkt)
    }
}
