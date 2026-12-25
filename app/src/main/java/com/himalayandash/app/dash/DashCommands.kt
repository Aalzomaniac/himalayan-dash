package com.himalayandash.app.dash

import java.io.ByteArrayOutputStream
import java.util.Calendar

/**
 * K1G control-plane commands for the Royal Enfield Himalayan 450 Tripper Dash.
 */
object DashCommands {
    private const val HOSTNAME_MAX = 200
    private const val ROAD_MAX = 64

    fun authRequest(): ByteArray =
        "0016000200000000020100054b314720000804000101".hexToBytes()

    fun authSendKey(ciphertext: ByteArray): ByteArray {
        require(ciphertext.size == 128) { "Expected 128-byte RSA ciphertext, got ${ciphertext.size}" }
        return "0095000200000000020100054B3147200008000080".hexToBytes() + ciphertext
    }

    fun initialBurst(hostname: String): List<ByteArray> = listOf(
        authRequest(),
        hostnameAnnounce(hostname),
        timeSync(),
        "0016000200000000020100054b314720030557000155".hexToBytes(),
        "0016000200000000020100054b3147200405560001aa".hexToBytes(),
        "0016000200000000020100054b3147200506050001aa".hexToBytes(),
        "0016000200000000020100054b3147200605170001aa".hexToBytes(),
        "001d000200000000020100054b314720080a020008aa55000000000000".hexToBytes(),
        ("0044000a00000000020100054b3147200906080001ff060300015506040001a2060f0001aa" +
            "0601000101054c000113052d00020000051b0001190521000132054d000132").hexToBytes(),
    )

    fun hostnameAnnounce(hostname: String): ByteArray {
        val raw = latin1Bytes(hostname.ifBlank { "HimalayanDash" }, HOSTNAME_MAX)
        val out = ByteArrayOutputStream()
        out.write("0021000200000000020100054b314720".hexToBytes())
        out.write(byteArrayOf(0x01, 0x06, 0x0B, 0x00, (raw.size + 1).toByte()))
        out.write(raw)
        out.write(0x00)
        val bytes = out.toByteArray()
        bytes[0] = ((bytes.size ushr 8) and 0xFF).toByte()
        bytes[1] = (bytes.size and 0xFF).toByte()
        return bytes
    }

    fun timeSync(cal: Calendar = Calendar.getInstance()): ByteArray =
        K1gPacket.build(
            K1gPacket.tlv(
                0x06,
                0x06,
                cal.get(Calendar.HOUR_OF_DAY),
                cal.get(Calendar.MINUTE),
                cal.get(Calendar.SECOND),
            )
        )

    fun navContext(): ByteArray = "0016000200000000020100054B31472000052E00011E".hexToBytes()

    fun emptyLists(): ByteArray =
        "002A000600000000020100054B31472000052F0001000530000100053100010005320001000533000100".hexToBytes()

    fun navStart(): ByteArray = "0016000200000000020100054B31472000068000010B".hexToBytes()

    fun navPlaceholder(): ByteArray = K1gPacket.build(K1gPacket.tlv(0x06, 0x0A, 0x00, 0x00))

    fun projectionFrame(): ByteArray = "0016000200000000020100054B314720000556000155".hexToBytes()

    fun projectionOn(): ByteArray = "0016000200000000020100054B314720000605000155".hexToBytes()

    fun projectionStop(): ByteArray = "0016000200000000020100054B3147200005560001AA".hexToBytes()

    fun projectionOff(): ByteArray = "0016000200000000020100054B3147200006050001AA".hexToBytes()

    fun frameDecodedIdr(): ByteArray = "0016000200000000020100054B314720000611000155".hexToBytes()

    fun frameDecodedP(): ByteArray = "0016000200000000020100054B314720000612000155".hexToBytes()

    fun buttonAck(code: Int): ByteArray = K1gPacket.build(K1gPacket.tlv(0x06, 0x80, code and 0xFF))

    fun zoomIcons(): ByteArray = K1gPacket.build(K1gPacket.tlv(0x06, 0x0C, 0x30))

    fun exitBack(): ByteArray = K1gPacket.build(K1gPacket.tlv(0x06, 0x80, 0x12))

    fun exitProjectionIdle(): ByteArray = K1gPacket.build(K1gPacket.tlv(0x06, 0x05, 0xAA))

    fun exitSessionBoundary(): ByteArray = K1gPacket.build(K1gPacket.tlv(0x05, 0x17, 0xAA))

    fun heartbeat(batteryPercent: Int, charging: Boolean, gpsOn: Boolean): ByteArray {
        val pkt = (
            "0049000b00000000020100054b3147200006080001ff0610000139060300015506040001a2060f0001aa" +
                "0601000101054c000113052d00020000051b0001190521000132054d000132"
            ).hexToBytes()
        patchByte(pkt, 0x06, 0x04, batteryPercent.coerceIn(0, 100) + 100)
        patchByte(pkt, 0x06, 0x0F, if (charging) 0x55 else 0xAA)
        patchByte(pkt, 0x06, 0x03, if (gpsOn) 0x55 else 0xAA)
        return pkt
    }

    /**
     * Route card keep-alive packet (0x007E template). Keeps the dash video decoder open.
     * By default hides the native maneuver bubble (0xFF) so Android Auto's rendered map owns the screen.
     */
    fun standbyRouteCard(
        title: String = "Android Auto",
        projectionActive: Boolean = true,
        clockHHMM: String = "0000",
    ): ByteArray {
        val template = (
            "007e001100000000020100054b314720250501001444657374696e6f20646520746573746520303100" +
                "050200013c050300013405050002000a05060001300507000130050800043033303305540001300509" +
                "0002004f0546000110050a000155050c000104050b0006303031303030055500012006050001aa060d0001aa"
            ).hexToBytes()
        val magicPos = indexOf(template, "4b314720".hexToBytes())
        val seqOff = magicPos + 4
        val oldTitleLen = ((template[seqOff + 3].toInt() and 0xFF) shl 8) or (template[seqOff + 4].toInt() and 0xFF)
        val prefix = template.copyOfRange(0, seqOff)
        val suffix = template.copyOfRange(seqOff + 5 + oldTitleLen, template.size)
        val titleBytes = latin1Bytes(title, ROAD_MAX) + 0x00.toByte()

        val out = ByteArrayOutputStream()
        out.write(prefix)
        out.write(0x00)
        out.write(byteArrayOf(0x05, 0x01))
        out.write((titleBytes.size ushr 8) and 0xFF)
        out.write(titleBytes.size and 0xFF)
        out.write(titleBytes)
        out.write(suffix)

        val pkt = out.toByteArray()
        patchByte(pkt, 0x06, 0x05, if (projectionActive) 0x55 else 0xAA)
        patchByte(pkt, 0x05, 0x02, 0xFF) // hide dash maneuver ring while AA draws full map
        patchWord(pkt, 0x05, 0x09, 0x0000)
        patchWord(pkt, 0x05, 0x05, 0x0000)
        if (clockHHMM.length == 4) {
            val etaMarker = byteArrayOf(0x05, 0x08, 0x00, 0x04)
            val etaIdx = lastIndexOf(pkt, etaMarker)
            if (etaIdx >= 0 && etaIdx + 7 < pkt.size) {
                for (i in 0 until 4) {
                    pkt[etaIdx + 4 + i] = clockHHMM[i].code.toByte()
                }
            }
        }
        pkt[0] = ((pkt.size ushr 8) and 0xFF).toByte()
        pkt[1] = (pkt.size and 0xFF).toByte()
        return pkt
    }

    private fun patchByte(pkt: ByteArray, type: Int, sub: Int, value: Int) {
        val marker = byteArrayOf(type.toByte(), sub.toByte(), 0x00, 0x01)
        val idx = lastIndexOf(pkt, marker)
        if (idx >= 0 && idx + 4 < pkt.size) {
            pkt[idx + 4] = (value and 0xFF).toByte()
        }
    }

    private fun patchWord(pkt: ByteArray, type: Int, sub: Int, value: Int) {
        val marker = byteArrayOf(type.toByte(), sub.toByte(), 0x00, 0x02)
        val idx = lastIndexOf(pkt, marker)
        if (idx >= 0 && idx + 5 < pkt.size) {
            pkt[idx + 4] = ((value ushr 8) and 0xFF).toByte()
            pkt[idx + 5] = (value and 0xFF).toByte()
        }
    }

    private fun lastIndexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in (haystack.size - needle.size) downTo 0) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun latin1Bytes(text: String, maxChars: Int): ByteArray =
        text.take(maxChars).toByteArray(Charsets.ISO_8859_1)
}
