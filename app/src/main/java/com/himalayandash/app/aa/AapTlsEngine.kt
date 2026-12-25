package com.himalayandash.app.aa

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import com.himalayandash.app.R
import org.conscrypt.Conscrypt
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Security
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.TrustManager
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager

/**
 * Conscrypt SSLEngine driver for the Android Auto Protocol (AAP) TLS tunnel.
 */
class AapTlsEngine(
    context: Context,
    private val onLog: (String) -> Unit,
) {
    private val sslContext: SSLContext = buildSslContext(context)
    private lateinit var engine: SSLEngine
    private lateinit var rxBuf: ByteBuffer
    private lateinit var txBuf: ByteBuffer
    private val controlOut = ByteArrayOutputStream()
    private val cryptoLock = Any()

    companion object {
        private const val MAX_FRAME_LEN = 131_080
        private const val HANDSHAKE_TIMEOUT_MS = 10_000L

        @Volatile
        private var providerInstalled = false

        private fun ensureConscrypt(): String? {
            if (!providerInstalled) {
                runCatching {
                    Security.insertProviderAt(Conscrypt.newProvider(), 1)
                    providerInstalled = true
                }
            }
            return Security.getProvider("Conscrypt")?.name
        }

        private fun buildSslContext(context: Context): SSLContext {
            val provider = ensureConscrypt()
            val ctx = if (provider != null) {
                SSLContext.getInstance("TLS", provider)
            } else {
                SSLContext.getInstance("TLS")
            }

            val cert = context.resources.openRawResource(R.raw.aa_cert).use { stream ->
                CertificateFactory.getInstance("X.509").generateCertificate(stream) as X509Certificate
            }
            val keyPem = context.resources.openRawResource(R.raw.aa_privkey).bufferedReader().use { it.readText() }
                .replace("\r", "")
                .replace("\n", "")
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
            val privKey: PrivateKey = KeyFactory.getInstance("RSA")
                .generatePrivate(PKCS8EncodedKeySpec(Base64.decode(keyPem, Base64.DEFAULT)))

            val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null)
                setCertificateEntry("aa", cert)
                setKeyEntry("aa", privKey, charArrayOf(), arrayOf(cert))
            }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(ks, charArrayOf())
            }
            val baseKm = kmf.keyManagers[0] as X509KeyManager
            val singleKm = object : X509ExtendedKeyManager() {
                override fun getClientAliases(k: String?, i: Array<out java.security.Principal>?) = baseKm.getClientAliases(k, i)
                override fun getServerAliases(k: String?, i: Array<out java.security.Principal>?) = baseKm.getServerAliases(k, i)
                override fun chooseServerAlias(k: String?, i: Array<out java.security.Principal>?, s: Socket?) = baseKm.chooseServerAlias(k, i, s)
                override fun getCertificateChain(alias: String?) = baseKm.getCertificateChain(alias)
                override fun getPrivateKey(alias: String?) = baseKm.getPrivateKey(alias)
                override fun chooseClientAlias(k: Array<out String>?, i: Array<out java.security.Principal>?, s: Socket?) = "aa"
                override fun chooseEngineClientAlias(k: Array<out String>?, i: Array<out java.security.Principal>?, e: SSLEngine?) = "aa"
            }

            val trustAll = arrayOf<TrustManager>(
                object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }
            )
            ctx.init(arrayOf(singleKm), trustAll, SecureRandom())
            return ctx
        }
    }

    fun performHandshake(input: DataInputStream, output: OutputStream): Boolean {
        engine = sslContext.createSSLEngine("android-auto", 5277).apply {
            useClientMode = true
            restrictNamedGroups(this)
        }
        val session = engine.session
        txBuf = ByteBuffer.allocateDirect(session.packetBufferSize.coerceAtLeast(32_768))
        rxBuf = ByteBuffer.allocateDirect(MAX_FRAME_LEN.coerceAtLeast(session.applicationBufferSize + 64))
        controlOut.reset()
        engine.beginHandshake()

        var pending = ByteArray(0)
        val deadline = SystemClock.elapsedRealtime() + HANDSHAKE_TIMEOUT_MS

        while (engine.handshakeStatus != SSLEngineResult.HandshakeStatus.FINISHED &&
            engine.handshakeStatus != SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING
        ) {
            if (SystemClock.elapsedRealtime() >= deadline) {
                onLog("AA TLS: handshake timeout")
                return false
            }

            when (engine.handshakeStatus) {
                SSLEngineResult.HandshakeStatus.NEED_UNWRAP -> {
                    if (pending.isEmpty()) {
                        pending = readTlsMessage(input, deadline) ?: return false
                    }
                    rxBuf.clear()
                    val src = ByteBuffer.wrap(pending)
                    val res = engine.unwrap(src, rxBuf)
                    runTasks(res)
                    when (res.status) {
                        SSLEngineResult.Status.OK -> {
                            pending = if (src.hasRemaining()) ByteArray(src.remaining()).also { src.get(it) } else ByteArray(0)
                        }
                        SSLEngineResult.Status.BUFFER_UNDERFLOW -> {
                            val more = readTlsMessage(input, deadline) ?: return false
                            pending += more
                        }
                        else -> {
                            onLog("AA TLS: unwrap failed (${res.status})")
                            return false
                        }
                    }
                }

                SSLEngineResult.HandshakeStatus.NEED_WRAP -> {
                    txBuf.clear()
                    val res = engine.wrap(ByteBuffer.allocate(0), txBuf)
                    runTasks(res)
                    if (res.status == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                        txBuf = ByteBuffer.allocateDirect(txBuf.capacity() * 2)
                        continue
                    }
                    txBuf.flip()
                    val bytes = ByteArray(txBuf.remaining()).also { txBuf.get(it) }
                    if (bytes.isNotEmpty()) {
                        val frame = buildRawAapFrame(chan = 0, flags = 3, type = 3, payload = bytes)
                        synchronized(output) {
                            output.write(frame)
                            output.flush()
                        }
                    }
                }

                SSLEngineResult.HandshakeStatus.NEED_TASK -> {
                    var task = engine.delegatedTask
                    while (task != null) {
                        task.run()
                        task = engine.delegatedTask
                    }
                }

                else -> return false
            }
        }

        onLog("AA TLS: connected (${engine.session.protocol} / ${engine.session.cipherSuite})")
        return true
    }

    private fun restrictNamedGroups(sslEngine: SSLEngine) {
        runCatching {
            val m = sslEngine.javaClass.getDeclaredMethod("setNamedGroups", Array<String>::class.java)
            m.isAccessible = true
            m.invoke(sslEngine, arrayOf("X25519", "P-256", "P-384"))
        }
    }

    fun decrypt(ciphertext: ByteArray, offset: Int, length: Int): ByteArray? = synchronized(cryptoLock) {
        rxBuf.clear()
        val src = ByteBuffer.wrap(ciphertext, offset, length)
        var rounds = 0
        while (src.hasRemaining() && rounds++ < 64) {
            val res = engine.unwrap(src, rxBuf)
            runTasks(res)
            when (res.status) {
                SSLEngineResult.Status.BUFFER_OVERFLOW -> {
                    val bigger = ByteBuffer.allocateDirect(rxBuf.capacity() * 2)
                    rxBuf.flip()
                    bigger.put(rxBuf)
                    rxBuf = bigger
                }
                SSLEngineResult.Status.BUFFER_UNDERFLOW,
                SSLEngineResult.Status.CLOSED -> break
                SSLEngineResult.Status.OK -> {
                    drainControlReplies()
                }
            }
        }
        val plain = ByteArray(rxBuf.position())
        rxBuf.flip()
        rxBuf.get(plain)
        return if (plain.isEmpty() && engine.session.protocol == "TLSv1.3") ByteArray(0) else plain.takeIf { it.isNotEmpty() }
    }

    fun encrypt(plain: ByteArray, offset: Int = 0, length: Int = plain.size): ByteArray = synchronized(cryptoLock) {
        txBuf.clear()
        val src = ByteBuffer.wrap(plain, offset, length)
        var rounds = 0
        while (src.hasRemaining() && rounds++ < 64) {
            val res = engine.wrap(src, txBuf)
            runTasks(res)
            when (res.status) {
                SSLEngineResult.Status.BUFFER_OVERFLOW -> {
                    val bigger = ByteBuffer.allocateDirect(txBuf.capacity() * 2)
                    txBuf.flip()
                    bigger.put(txBuf)
                    txBuf = bigger
                }
                SSLEngineResult.Status.CLOSED -> break
                else -> Unit
            }
        }
        txBuf.flip()
        val enc = ByteArray(txBuf.remaining()).also { txBuf.get(it) }
        return if (controlOut.size() > 0) {
            val prefix = controlOut.toByteArray()
            controlOut.reset()
            prefix + enc
        } else {
            enc
        }
    }

    private fun drainControlReplies() {
        while (engine.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_WRAP) {
            txBuf.clear()
            val res = engine.wrap(ByteBuffer.allocate(0), txBuf)
            runTasks(res)
            if (txBuf.position() == 0) break
            txBuf.flip()
            val b = ByteArray(txBuf.remaining()).also { txBuf.get(it) }
            controlOut.write(b)
        }
    }

    private fun readTlsMessage(input: DataInputStream, deadline: Long): ByteArray? {
        while (SystemClock.elapsedRealtime() < deadline) {
            val header = ByteArray(6)
            input.readFully(header)
            val totalLen = ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
            val payloadLen = totalLen - 2
            if (payloadLen < 0 || payloadLen > MAX_FRAME_LEN) return null
            val payload = ByteArray(payloadLen)
            input.readFully(payload)
            val msgType = ((header[4].toInt() and 0xFF) shl 8) or (header[5].toInt() and 0xFF)
            // Skip late VERSION_RESPONSE (chan 0, type 2) if any
            if ((header[0].toInt() and 0xFF) == 0 && msgType == 2) continue
            return payload
        }
        return null
    }

    private fun runTasks(res: SSLEngineResult) {
        if (res.handshakeStatus == SSLEngineResult.HandshakeStatus.NEED_TASK) {
            var task = engine.delegatedTask
            while (task != null) {
                task.run()
                task = engine.delegatedTask
            }
        }
    }

    fun release() {
        runCatching { engine.closeOutbound() }
    }
}

internal fun buildRawAapFrame(chan: Int, flags: Int, type: Int, payload: ByteArray): ByteArray {
    val sizeField = payload.size + 2
    val out = ByteArray(6 + payload.size)
    out[0] = chan.toByte()
    out[1] = flags.toByte()
    out[2] = ((sizeField ushr 8) and 0xFF).toByte()
    out[3] = (sizeField and 0xFF).toByte()
    out[4] = ((type ushr 8) and 0xFF).toByte()
    out[5] = (type and 0xFF).toByte()
    payload.copyInto(out, 6)
    return out
}
