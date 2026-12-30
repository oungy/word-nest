package io.github.oungy.wordnest.data.remote.deepseek

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.oungy.wordnest.domain.chat.Effort
import io.github.oungy.wordnest.domain.chat.Message
import io.github.oungy.wordnest.domain.chat.SearchOutcome
import io.github.oungy.wordnest.domain.chat.TokenUsage
import io.github.oungy.wordnest.domain.chat.Prompt
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

// Uses Android's real HTTPS stack, framing and SSE reader on a disconnected
// emulator. Only this test substitutes the destination. No network connection
// leaves loopback, no device-wide TLS settings change, and no account is used.
@RunWith(AndroidJUnit4::class)
class LoopbackHttpsTest {
    @Test fun authenticatedHeadersStreamingAndErrorsOverLocalTls() = runBlocking {
        val alias = "wordnest.test." + UUID.randomUUID()
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                    .setKeySize(256)
                    // Conscrypt can supply the handshake transcript hash to the signer.
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
                    .build())
            }.generateKeyPair()
            val cert = checkNotNull(store.getCertificate(alias))
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            keys.init(store, null)
            val pinned = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null)
                setCertificateEntry(alias, cert)
            }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            trust.init(pinned)
            val server = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
            val tls = SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
            val host = "127.0.0.1"
            server.serverSocketFactory.createServerSocket(0, 2, InetAddress.getByName(host)).use { listener ->
                listener.soTimeout = 10_000
                val client = DeepSeekClient { endpoint ->
                    check(endpoint.protocol == "https" && endpoint.host == "api.deepseek.com")
                    val url = URL("https", host, listener.localPort, endpoint.file)
                    (url.openConnection(Proxy.NO_PROXY) as HttpsURLConnection).apply {
                        sslSocketFactory = tls.socketFactory
                        setHostnameVerifier { name, session ->
                            name == host && session.peerCertificates.first() == cert
                        }
                    }
                }
                val synthetic = UUID.randomUUID().toString()
                val first = CountDownLatch(1)
                val thinking = CountDownLatch(1)
                val searching = CountDownLatch(1)
                val events = mutableListOf<String>()
                val peer = async(Dispatchers.IO) {
                    for (status in listOf(200, 200, 200, 200, 401, 402, 403, 429, 503)) {
                        listener.accept().use connection@{ socket ->
                            socket.soTimeout = 10_000
                            val request = readRequest(socket, synthetic)
                            val out = socket.getOutputStream()
                            fun write(value: String) { out.write(value.toByteArray()); out.flush() }
                            if (status != 200) {
                                write("HTTP/1.1 $status Error\r\nConnection: close\r\nContent-Length: 0\r\n\r\n")
                            } else if (request.isEmpty()) {
                                write("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: application/json\r\n\r\n")
                                write("""{"data":[{"id":"deepseek-flash","max_output_tokens":3000,
                                    "effort":{"supported_levels":["high"]}}]}""")
                            } else {
                                val json = strictObject(request)
                                check(json["messages"].asJsonArray[0].asJsonObject.text("content") == "怎么用 book？")
                                check(json["stream"].asBoolean && !request.contains(synthetic))
                                write("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: text/event-stream\r\n\r\n")
                                if (json.has("tools")) {
                                    check(json["tools"].asJsonArray.single().asJsonObject.text("type") == "deepseek_web_search")
                                    check(!json.has("tool_choice") && !json.has("response_format"))
                                    val start = """{"id":"search1","type":"deepseek_web_search","index":0,"kind":"search"}"""
                                    val link = "https://example.org/verbs"
                                    val sources = """[{"type":"url","url":"$link","title":"Book"}]"""
                                    val call = start.dropLast(1) + ""","status":"completed","sources":$sources}"""
                                    val cite = """{"url":"$link","start_index":1,"end_index":3}"""
                                    val event = """{"type":"call_started","step":0,"call":$start}"""
                                    write("""data: {"choices":[{"delta":{},"server_tool_event":$event}]}""" + "\n\n")
                                    check(searching.await(5, TimeUnit.SECONDS))
                                    val tools = """[{"index":0,"calls":[$call]}]"""
                                    val refs = """[{"type":"url_citation","url_citation":$cite}]"""
                                    val delta = """{"content":"📖预订","server_tool_calls":$tools,"annotations":$refs}"""
                                    write("""data: {"choices":[{"delta":$delta,"finish_reason":"stop"}]}""" + "\n\n")
                                    write("data: [DONE]\n\n")
                                    return@connection
                                }
                                if (json.has("reasoning_effort")) {
                                    check(json.text("reasoning_effort") == "high")
                                    check(json["thinking"].asJsonObject.text("type") == "enabled")
                                    check(json["max_tokens"].asInt == 3000)
                                    write("""data: {"choices":[{"delta":{"reasoning_content":"private"}}]}""" + "\n\n")
                                    check(thinking.await(5, TimeUnit.SECONDS))
                                    write("""data: {"choices":[{"delta":{"content":"预订📖"},"finish_reason":"stop"}],"usage":{"completion_tokens":23,"completion_tokens_details":{"reasoning_tokens":18}}}""" + "\n\n")
                                    write("data: [DONE]\n\n")
                                    return@connection
                                }
                                check(json["thinking"].asJsonObject.text("type") == "disabled")
                                write(": heartbeat\r\n\r\ndata: {\"choices\":[{\"delta\":{\"content\":\"预订\"}}]}\r\n\r\n")
                                check(first.await(5, TimeUnit.SECONDS)) // The UI can update before the answer ends.
                                write("data: {\"choices\":[{\"delta\":{\"content\":\"📖\"},\"finish_reason\":\"stop\"}]}\n\n")
                                write("data: [DONE]\n\n")
                            }
                        }
                    }
                }
                withTimeout(30_000) {
                    val info = client.catalog(synthetic).single()
                    val model = info.id
                    assertEquals("deepseek-flash", model)
                    assertEquals(setOf(Effort.Quick, Effort.High), info.supported)
                    val prompt = Prompt(listOf(Message("user", "怎么用 book？")))
                    val result = client.complete(synthetic, model, prompt) { events.add(it); first.countDown() }
                    assertEquals("预订📖", result)
                    assertEquals(listOf("预订", "📖"), events)
                    val counts = mutableListOf<TokenUsage>()
                    val reply = client.chat(synthetic, info, prompt, Effort.High,
                        { thinking.countDown() }, counts::add, events::add)
                    assertEquals("预订📖", reply)
                    assertEquals(listOf("预订", "📖", "预订📖"), events)
                    assertEquals(listOf(TokenUsage(23, 18, null)), counts)
                    val states = mutableListOf<Boolean>()
                    val (answer, evidence) = client.search(synthetic, info, prompt, Effort.Quick,
                        { fail() }, {}, { states.add(it); if (it) searching.countDown() }, {})
                    assertEquals(listOf(true, false), states)
                    assertEquals(SearchOutcome.Cited, evidence.outcome)
                    val citation = evidence.citations.single()
                    assertEquals("预订", answer.substring(citation.start, citation.end))
                    assertEquals("https://example.org/verbs", citation.url)
                    for (expected in listOf(AiIssue.Auth, AiIssue.Balance, AiIssue.Forbidden, AiIssue.RateLimit, AiIssue.Busy)) {
                        val failure = runCatching { client.complete(synthetic, model, prompt) }.exceptionOrNull()
                        assertEquals(expected, (failure as AiFailure).issue)
                        assertNull(failure.message)
                    }
                    peer.await()
                }
            }
        } finally {
            store.deleteEntry(alias)
        }
    }

    private fun readRequest(socket: Socket, token: String): String {
        val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
        fun line(): String = buildString {
            while (length < 4096) {
                val ch = input.readUnsignedByte().toChar()
                if (ch == '\n') return@buildString
                if (ch != '\r') append(ch)
            }
            error("Unexpected HTTP header length")
        }
        val start = line()
        val headers = generateSequence { line().takeIf { it.isNotEmpty() } }
            .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        check(headers["authorization"] == "Bearer $token")
        val length = headers["content-length"]?.toInt() ?: 0
        check(length in 0..16_384)
        check(start == if (length == 0) "GET /models HTTP/1.1" else "POST /chat/completions HTTP/1.1")
        return ByteArray(length).also(input::readFully).toString(Charsets.UTF_8)
    }
}
