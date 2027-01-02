package com.allient.folio

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.Closeable
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.*
import kotlin.concurrent.thread

/**
 * AndroidTest only. Temporary TLS certificate, loopback only, no real credentials.
 * The app sends the generated JPEG through the production RemoteTeacher and HttpsURLConnection.
 */
internal class CoachLoopback(
    private val context: Context,
    private val status: Int = 200,
    private val rejectThinkingOnce: Boolean = false,
    private val answer: (Int,JSONObject) -> String,
) : Closeable {
    private val serverKeys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val alias = "coach-test-" + UUID.randomUUID()
    private val originalTls = HttpsURLConnection.getDefaultSSLSocketFactory()
    private val originalVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
    private val server: SSLServerSocket
    private val worker: Thread
    private val count = AtomicInteger()
    val calls get() = count.get()
    @Volatile private var error: Throwable? = null

    init {
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore").apply {
            initialize(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN)
                .setDigests(KeyProperties.DIGEST_NONE,KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_SHA384,KeyProperties.DIGEST_SHA512)
                .setKeySize(256).build())
        }.generateKeyPair()
        val cert = serverKeys.getCertificate(alias)
        val manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        manager.init(serverKeys,null)
        val loopback = InetAddress.getByName("127.0.0.1")
        server = SSLContext.getInstance("TLS").apply { init(manager.keyManagers,null,null) }
            .serverSocketFactory.createServerSocket(0,5,loopback) as SSLServerSocket
        server.enabledProtocols = arrayOf("TLSv1.2")
        server.enabledCipherSuites = arrayOf("TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256")
        val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry(alias,cert)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
        HttpsURLConnection.setDefaultSSLSocketFactory(SSLContext.getInstance("TLS").apply {
            init(null,trust.trustManagers,null)
        }.socketFactory)
        HttpsURLConnection.setDefaultHostnameVerifier { host,session ->
            host == "127.0.0.1" && session.peerCertificates.first() == cert
        }
        worker = thread(isDaemon=true) {
            while (!server.isClosed) {
                try {
                    server.accept().use { client ->
                        client.soTimeout = 8000
                        val input = client.getInputStream()
                        fun header(): String = buildString {
                            while (true) {
                                val byte = input.read()
                                check(byte >= 0 && length < 8192)
                                if (byte == 10) break
                                if (byte != 13) append(byte.toChar())
                            }
                        }
                        check(header().startsWith("POST /chat/completions "))
                        var length = 0
                        while (true) {
                            val line = header()
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:",true)) length = line.substringAfter(':').trim().toInt()
                        }
                        check(length in 1..4_000_000)
                        val bytes = ByteArray(length)
                        java.io.DataInputStream(input).readFully(bytes)
                        val body = JSONObject(String(bytes,Charsets.UTF_8))
                        check(body.getBoolean("stream") && !body.has("tools"))
                        check(body.getString("model") == "deepseek-flash")
                        check(body.getJSONObject("response_format").getString("type") == "json_object")
                        if (rejectThinkingOnce && calls > 0) check(!body.has("thinking"))
                        else check(body.getJSONObject("thinking").getString("type") in setOf("enabled", "disabled"))
                        val messages = body.getJSONArray("messages")
                        check(messages.length() == 2)
                        val content = messages.getJSONObject(1).getJSONArray("content")
                        val image = content.getJSONObject(1).getJSONObject("image_url").getString("url")
                        check(image.startsWith("data:image/jpeg;base64,"))
                        val jpeg = image.substringAfter(',').bytes64()
                        val bitmap = android.graphics.BitmapFactory.decodeByteArray(jpeg,0,jpeg.size)
                        check(bitmap != null && bitmap.width > 32 && bitmap.height > 32)
                        bitmap.recycle()
                        val reply = answer(count.incrementAndGet(),body)
                        val mime = if (reply.startsWith("data:")) "text/event-stream" else "application/json"
                        val payload = reply.toByteArray()
                        val code = if (rejectThinkingOnce && calls == 1) 400 else status
                        val head = "HTTP/1.1 $code Test\r\nContent-Type: $mime; charset=utf-8\r\nContent-Length: " +
                            payload.size + "\r\nConnection: close\r\n\r\n"
                        client.getOutputStream().apply { write(head.toByteArray()); write(payload); flush() }
                    }
                } catch (e: Throwable) {
                    if (!server.isClosed) error = e
                    break
                }
            }
        }
    }

    fun provider(model: String = "deepseek-flash", limit: Int = 24000): RemoteTeacher {
        val cfg = profileFor("DeepSeek").put("base","https://127.0.0.1:" + server.localPort)
            .put("model",model).put("key","synthetic").put("limit",limit)
        if (!cfg.acceptsCoachImages()) throw CoachFailure(InkError.UNCONFIGURED)
        return RemoteTeacher(cfg,InkVault(context))
    }

    override fun close() {
        HttpsURLConnection.setDefaultSSLSocketFactory(originalTls)
        HttpsURLConnection.setDefaultHostnameVerifier(originalVerifier)
        server.close()
        worker.join(2000)
        serverKeys.deleteEntry(alias)
        error?.let { throw AssertionError("Loopback server failed at request $calls",it) }
    }

    companion object {
        fun full(text: String) =
            """{"choices":[{"index":0,"message":{"role":"assistant","content":${JSONObject.quote(text)}},"finish_reason":"stop"}]}"""
        fun stream(text: String): String {
            val first = JSONObject.quote(text.take(11))
            val second = JSONObject.quote(text.drop(11))
            return """data: {"choices":[{"delta":{"reasoning_content":"hidden","content":null},"finish_reason":null}]}

data: {"choices":[{"index":0,"delta":{"content":$first},"finish_reason":null}]}

data: {"choices":[{"index":0,"delta":{"content":$second},"finish_reason":"stop"}]}

data: [DONE]

"""
        }
    }
}
