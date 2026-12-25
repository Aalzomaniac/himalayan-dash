package com.himalayandash.app.dash

import java.io.ByteArrayOutputStream

/** Single Type-Length-Value entry inside a K1G frame. */
data class Tlv(val type: Int, val sub: Int, val value: ByteArray = ByteArray(0)) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Tlv) return false
        return type == other.type && sub == other.sub && value.contentEquals(other.value)
    }

    override fun hashCode(): Int {
        var result = type
        result = 31 * result + sub
        result = 31 * result + value.contentHashCode()
        return result
    }
}

/**
 * K1G packet codec for the Royal Enfield Himalayan 450 Tripper Dash (Visteon K-Dash).
 *
 * Outgoing (phone -> dash):
 *   [0..1]   outerLen  (big-endian total byte length)
 *   [2..3]   segCount  (1 fixed header + N TLVs)
 *   [4..7]   0x00000000
 *   [8..11]  0x02 0x01 0x00 0x05
 *   [12..15] "K1G " (0x4B 0x31 0x47 0x20)
 *   [16]     rolling sequence byte (0..255)
 *   [17..]   TLV entries: (type:1)(sub:1)(len:2be)(value:len)
 *
 * Incoming (dash -> phone):
 *   [0..1]   outerLen
 *   [2..3]   segCount
 *   [4..7]   dash header bytes
 *   [8..]    TLV entries
 */
object K1gPacket {
    private val MAGIC = byteArrayOf(0x4B, 0x31, 0x47, 0x20) // "K1G "
    private val FIXED_HEADER = byteArrayOf(
        0x00, 0x00, 0x00, 0x00,
        0x02, 0x01, 0x00, 0x05,
        0x4B, 0x31, 0x47, 0x20,
    )

    fun tlv(type: Int, sub: Int, vararg values: Int): Tlv =
        Tlv(type, sub, ByteArray(values.size) { values[it].toByte() })

    fun tlv(type: Int, sub: Int, value: ByteArray): Tlv = Tlv(type, sub, value)

    fun build(vararg tlvs: Tlv): ByteArray {
        val segCount = 1 + tlvs.size
        val out = ByteArrayOutputStream()
        out.write(0)
        out.write(0)
        out.write((segCount ushr 8) and 0xFF)
        out.write(segCount and 0xFF)
        out.write(FIXED_HEADER)
        out.write(0) // seq placeholder
        for (item in tlvs) {
            out.write(item.type and 0xFF)
            out.write(item.sub and 0xFF)
            out.write((item.value.size ushr 8) and 0xFF)
            out.write(item.value.size and 0xFF)
            out.write(item.value)
        }
        val bytes = out.toByteArray()
        bytes[0] = ((bytes.size ushr 8) and 0xFF).toByte()
        bytes[1] = (bytes.size and 0xFF).toByte()
        return bytes
    }

    fun patchSeq(packet: ByteArray, seq: Int): ByteArray {
        val copy = packet.copyOf()
        val magicIndex = indexOfMagic(copy)
        if (magicIndex >= 0 && magicIndex + 4 < copy.size) {
            copy[magicIndex + 4] = (seq and 0xFF).toByte()
        }
        copy[0] = ((copy.size ushr 8) and 0xFF).toByte()
        copy[1] = (copy.size and 0xFF).toByte()
        return copy
    }

    fun parseIncoming(data: ByteArray, length: Int = data.size): List<Tlv> {
        if (length < 8 || length > data.size) return emptyList()
        val segCount = ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
        val tlvs = mutableListOf<Tlv>()
        var offset = 8
        var count = 0
        while (count < segCount && offset + 4 <= length) {
            val type = data[offset].toInt() and 0xFF
            val sub = data[offset + 1].toInt() and 0xFF
            val len = ((data[offset + 2].toInt() and 0xFF) shl 8) or (data[offset + 3].toInt() and 0xFF)
            offset += 4
            if (offset + len > length) break
            tlvs += Tlv(type, sub, data.copyOfRange(offset, offset + len))
            offset += len
            count++
        }
        return tlvs
    }

    private fun indexOfMagic(bytes: ByteArray): Int {
        outer@ for (i in 0..bytes.size - MAGIC.size) {
            for (j in MAGIC.indices) {
                if (bytes[i + j] != MAGIC[j]) continue@outer
            }
            return i
        }
        return -1
    }
}

internal fun String.hexToBytes(): ByteArray {
    val clean = replace(" ", "")
    return ByteArray(clean.length / 2) { idx ->
        clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
    }
}
