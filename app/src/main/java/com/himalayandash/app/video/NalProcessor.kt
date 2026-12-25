package com.himalayandash.app.video

/**
 * Splits Annex-B output from MediaCodec into NAL units for the Himalayan 450 Tripper Dash:
 * - Caches SPS (7) and PPS (8)
 * - Patches Baseline SPS constraint/level to 0x00 / 0x29 (Level 4.1) so dash firmware accepts it
 * - Prepends SPS + PPS before every IDR (5) frame
 * - Drops SEI (6) and AUD (9)
 */
class NalProcessor(
    private val onNal: (nal: ByteArray, isKeyFrame: Boolean) -> Unit,
) {
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null

    fun process(annexB: ByteArray) {
        for (nal in splitAnnexB(annexB)) {
            if (nal.isEmpty()) continue
            when (val type = nal[0].toInt() and 0x1F) {
                7 -> sps = normalizeSpsForDash(nal)
                8 -> pps = nal
                5 -> emitIdr(nal)
                6, 9 -> Unit
                else -> if (type in 1..4 || type in 10..12) {
                    onNal(nal, false)
                }
            }
        }
    }

    private fun emitIdr(idr: ByteArray) {
        val s = sps ?: return
        val p = pps ?: return
        val bundled = s + START_CODE_4 + p + START_CODE_4 + idr
        onNal(bundled, true)
    }

    private fun splitAnnexB(data: ByteArray): List<ByteArray> {
        val nals = mutableListOf<ByteArray>()
        var start = -1
        var i = 0
        while (i < data.size) {
            val scLen = startCodeLength(data, i)
            if (scLen == 0) {
                i++
            } else {
                if (start >= 0 && i > start) {
                    nals += data.copyOfRange(start, i)
                }
                start = i + scLen
                i += scLen
            }
        }
        if (start in 0 until data.size) {
            nals += data.copyOfRange(start, data.size)
        }
        return nals
    }

    private fun startCodeLength(data: ByteArray, i: Int): Int = when {
        i + 2 >= data.size || data[i] != 0.toByte() || data[i + 1] != 0.toByte() -> 0
        data[i + 2] == 1.toByte() -> 3
        i + 3 < data.size && data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte() -> 4
        else -> 0
    }

    companion object {
        private val START_CODE_4 = byteArrayOf(0, 0, 0, 1)
        private const val PROFILE_BASELINE = 0x42
        private const val LEVEL_4_1 = 0x29

        private fun normalizeSpsForDash(sps: ByteArray): ByteArray {
            val isBaseline = sps.size >= 4 &&
                (sps[0].toInt() and 0x1F) == 7 &&
                (sps[1].toInt() and 0xFF) == PROFILE_BASELINE
            if (!isBaseline || (sps[3].toInt() and 0xFF) > LEVEL_4_1) return sps
            return sps.copyOf().apply {
                this[2] = 0x00
                this[3] = LEVEL_4_1.toByte()
            }
        }
    }
}
