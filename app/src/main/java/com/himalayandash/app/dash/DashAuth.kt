package com.himalayandash.app.dash

import java.math.BigInteger
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.spec.RSAPublicKeySpec
import javax.crypto.Cipher

/**
 * RSA-1024 + AES-256 handshake state machine for the Himalayan 450 Tripper Dash.
 *
 * The dash emits modulus (07 00) and exponent (07 03), possibly in separate packets.
 * We encrypt (SSID || 32-byte AES-256 key) with RSA/ECB/PKCS1Padding and wait for 07 01 01.
 */
class DashAuth(private val ssid: String) {
    sealed interface AuthResult {
        data class SendKey(val packet: ByteArray) : AuthResult
        data object Confirmed : AuthResult
        data object Rejected : AuthResult
        data object None : AuthResult
    }

    private var modulus: BigInteger? = null
    private var exponent: BigInteger? = null
    private var keySent = false

    @Volatile
    var sessionKey: ByteArray? = null
        private set

    fun ingest(tlv: Tlv): AuthResult {
        if (tlv.type != 0x07) return AuthResult.None
        return when (tlv.sub) {
            0x00 -> {
                if (modulus == null && tlv.value.isNotEmpty()) {
                    modulus = BigInteger(1, tlv.value)
                }
                maybeSendKey()
            }
            0x03 -> {
                if (exponent == null && tlv.value.isNotEmpty()) {
                    exponent = BigInteger(1, tlv.value)
                }
                maybeSendKey()
            }
            0x01 -> {
                if (tlv.value.firstOrNull() == 0x01.toByte()) AuthResult.Confirmed else AuthResult.Rejected
            }
            else -> AuthResult.None
        }
    }

    fun reset() {
        modulus = null
        exponent = null
        keySent = false
        sessionKey = null
    }

    private fun maybeSendKey(): AuthResult {
        val m = modulus ?: return AuthResult.None
        val e = exponent ?: return AuthResult.None
        if (keySent) return AuthResult.None

        val packet = runCatching {
            val aesKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val payload = ssid.toByteArray(Charsets.UTF_8) + aesKey
            val pubKey = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(m, e))
            val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
            cipher.init(Cipher.ENCRYPT_MODE, pubKey)
            val encrypted = cipher.doFinal(payload)
            sessionKey = aesKey
            DashCommands.authSendKey(encrypted)
        }.getOrNull()

        return if (packet == null) {
            modulus = null
            exponent = null
            sessionKey = null
            AuthResult.None
        } else {
            keySent = true
            AuthResult.SendKey(packet)
        }
    }
}
