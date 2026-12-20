package com.hermes.chat

import com.hermes.chat.data.remote.*
import com.hermes.chat.data.model.*
import com.hermes.chat.data.local.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

class HermesApiTest {
    private val api = HermesApi()
    private val health = """{"platform":"hermes-agent","status":"ok"}"""
    private val features = """{"platform":"hermes-agent","model":"hermes-agent","features":{"run_events_sse":true,"run_submission":true,"run_status":true}}"""
    private fun MockWebServer.cfg() = Connection(lan = url("/").toString(), apiKey = "lab-only", allowLanHttp = true)
    private fun MockWebServer.ready() = Ready(cfg().candidates().first(), true, listOf("hermes-agent"), 2)
    private fun body(json: String) = MockResponse().setHeader("Content-Type","application/json").setBody(json)
    private fun sse(value: String) = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(value)
    private val turns = listOf(ChatMessage("user","a"), ChatMessage("assistant","b"), ChatMessage("user","你好"))
    private fun bad(block: () -> Unit) = assertThrows(Problem::class.java) { block() }

    @Test fun preservesCodeAndQuotedFences() {
        val s = com.hermes.chat.ui.replySections("第一段\n\n```kt\n  print(1)\n```\n\n下一段")
        assertEquals(3, s.size)
        assertEquals("kt", s[1].language)
        assertEquals("  print(1)", s[1].text)
        for (value in listOf("```\n未结束", "> ```\n> 引用\n> ```", "行内 ``` 文字")) {
            val one = com.hermes.chat.ui.replySections(value).single()
            assertEquals(value, one.text)
            assertNull(one.language)
        }
    }

    @Test fun textDocumentBecomesOneTurnOfTextOnly() {
        val file = java.io.File.createTempFile("document", ".txt")
        try {
            file.writeText("\uFEFF我的笔记\n第二行")
            val document = Attachment("旅行.txt", "text/plain", file.length(), file.absolutePath)
            val current = ChatMessage("user", "总结", listOf(document)).prepare()
            assertTrue(current.attachments.isEmpty())
            assertEquals("总结\n\n【文本附件 · 旅行.txt】\n我的笔记\n第二行", current.content)
            assertFalse(current.content.contains(file.absolutePath))
            bad { ChatMessage("user", "a".repeat(64000), listOf(document)).prepare() }
            file.writeBytes(byteArrayOf(-1, -1, -1, -1))
            bad { document.readText() }
            file.writeText("binary\u0000payload")
            bad { document.readText() }
            file.writeText("a".repeat(60001))
            bad { document.readText() }
        } finally { file.delete() }
    }

    @Test fun interruptedServerAndOversizedApprovalAreNotActionable() {
        val event = Frame("run.interrupted", """{"output":"收到一部分"}""", null)
        assertEquals("收到一部分", (Wire.parse(event, "rid").single() as Signal.Failure).partial)
        bad { Wire.parse(Frame("approval.request", JSONObject().put("command", "x".repeat(22000)).toString(), null), "r") }
    }

    @Test fun pathPrefixesAndPorts() {
        assertEquals("http://192.168.1.7:8642/v1", endpoint("192.168.1.7", Route.LAN).base.toString())
        assertEquals("http://192.168.1.7:8642/v1", endpoint("192.168.1.7:8642/v1/", Route.LAN).base.toString())
        assertEquals("https://edge.example/p/home/v1/runs",
            endpoint("https://edge.example/p/home/v1/chat/completions/", Route.TUNNEL).url("runs").toString())
        assertEquals("https://edge.example/v10/api/v1", endpoint("edge.example/v10/api/", Route.TUNNEL).base.toString())
        assertEquals("https://example.com/v1", endpoint("example.com/v1/models", Route.TUNNEL).base.toString())
    }

    @Test fun refusePublicHttpAndCredentialUrls() {
        for (host in listOf("http://example.org", "http://8.8.8.8", "http://172.32.1.2", "http://10.1.1.1.example.org",
            "https://foo:bar@example.com", "https://example.com/#token", "https://example.com/?k=token", "ftp://10.0.0.2")) {
            bad { endpoint(host, Route.LAN) }
        }
        bad { endpoint("http://10.0.0.1", Route.TUNNEL) }
        bad { Connection("10.0.0.1", apiKey = "a").validated() }
        bad { Connection("10.0.0.1", apiKey = "a\r\nX: attack", allowLanHttp = true).validated() }
        bad { "../status".checkedId() }
        bad { "..".checkedId() }
    }

    @Test fun privateRanges() {
        for (h in listOf("10.0.0.1", "192.168.0.7", "172.31.0.1", "172.16.1.1", "100.64.0.2", "localhost",
            "127.0.0.1", "::1", "fd00::42", "box.local")) assertTrue(h, localHost(h))
        for (h in listOf("192.169.1.1","100.128.0.1","172.15.0.1","10.1.3","012.0.0.1","0.0.0.0")) assertFalse(h, localHost(h))
    }

    @Test fun parseNamedAndMultilineSse() = runBlocking {
        val b = Buffer().writeUtf8("\uFEFF: keepalive\r\nid: 8\r\nevent: message.delta\r\ndata: {\"delta\":\r\ndata: \" hi \"}\r\n\r\n: hi\ndata: [DONE]\n\n")
        val list = mutableListOf<Frame>()
        frames(b) { list.add(it); true }
        assertEquals(2, list.size)
        assertEquals(8L, list[0].seq)
        assertEquals(Signal.Text(" hi "), Wire.parse(list.first()).single())
        assertEquals(Signal.Final(null), Wire.parse(list.last()).single())
    }

    @Test fun chatTokensAndFinish() {
        val frame = Frame("", """{"choices":[{"delta":{"content":"字","reasoning_content":"想"},"finish_reason":"stop"}]}""", null)
        assertEquals(listOf(Signal.Note("想"), Signal.Text("字"), Signal.Final(null)), Wire.parse(frame))
        val truncated = Frame("", """{"choices":[{"delta":{"content":"短"},"finish_reason":"length"}]}""", null)
        assertTrue(Wire.parse(truncated).last() is Signal.Failure)
        val err = Frame("", """{"error":{"message":"never show this"}}""",null)
        assertFalse(Wire.parse(err).toString().contains("never show"))
    }

    @Test fun approvalAllowList() {
        val frame = Frame("", """{"event":"approval.request","run_id":"run_a","request_id":"12","command":"echo demo","choices":["once","always","other","deny"]}""", null)
        val ask = (Wire.parse(frame,"run_a").single() as Signal.Ask).request
        assertEquals(listOf("once","deny"), ask.options)
        assertEquals(ask, ApprovalRequest.stored(ask.json()))
        val text = Wire.parse(Frame("message.delta", "Try /approve or /deny", null))
        assertTrue(text.single() is Signal.Text)
        bad { Wire.parse(frame,"run_b") }
    }

    @Test fun incompleteRunIsNotSuccess() {
        for (d in listOf("""{"event":"run.completed","output":null}""",
            """{"event":"run.completed","partial":true,"output":"half"}""",
            """{"event":"run.failed"}""", """{"event":"run.cancelled"}""")) {
            assertTrue(Wire.parse(Frame("",d,null)).single() is Signal.Failure)
        }
    }

    @Test fun firstHealthCallHasNoSecretAndLanNeverGetsAccessToken() = runBlocking {
        MockWebServer().use { s ->
            s.enqueue(body(health))
            s.enqueue(body(features))
            val conf = s.cfg().copy(tunnel = "edge.example", cfId = "client", cfSecret = "secret")
            val ready = api.choose(conf)
            assertTrue(ready.runs)
            assertEquals(Route.LAN, ready.endpoint.route)
            val probe = s.takeRequest()
            assertEquals("/v1/health", probe.path)
            assertNull(probe.getHeader("Authorization"))
            val check = s.takeRequest()
            assertEquals("Bearer lab-only", check.getHeader("Authorization"))
            assertNull(check.getHeader("CF-Access-Client-Secret"))
            assertNull(check.getHeader("CF-Access-Client-Id"))
            assertFalse(conf.toString().contains("lab-only"))
        }
    }

    @Test fun neverSendBearerToUnexpectedLanService() = runBlocking {
        MockWebServer().use { s ->
            s.enqueue(body("""{"status":"ok","platform":"another-server"}"""))
            val result = runCatching { api.choose(s.cfg()) }
            assertTrue(result.isFailure)
            assertEquals(1, s.requestCount)
            assertNull(s.takeRequest().getHeader("Authorization"))
        }
    }

    @Test fun autoFallbackOverRealTlsSendsCloudflareHeadersOnlyToPublicEntry() = runBlocking {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build()
        val gateway = HermesApi(client)
        MockWebServer().use { lan ->
            MockWebServer().use { remote ->
                remote.useHttps(serverTls.sslSocketFactory(), false)
                lan.enqueue(MockResponse().setResponseCode(503))
                remote.enqueue(body(features))
                remote.enqueue(body("""{"run_id":"run_xyz","status":"queued"}""").setResponseCode(202))
                val cfg = lan.cfg().copy(tunnel = remote.url("/p/me").toString(), cfId = "cid", cfSecret = "client-secret")
                val chosen = gateway.choose(cfg)
                assertEquals(Route.TUNNEL, chosen.endpoint.route)
                val id = gateway.create(cfg, chosen, turns, "android-x","key-1")
                assertEquals("run_xyz",id)
                assertEquals(1,lan.requestCount)
                assertEquals("/p/me/v1/capabilities", remote.takeRequest().path)
                val post = remote.takeRequest()
                assertEquals("Bearer lab-only", post.getHeader("Authorization"))
                assertEquals("cid", post.getHeader("CF-Access-Client-Id"))
                assertEquals("client-secret", post.getHeader("CF-Access-Client-Secret"))
                assertEquals("key-1", post.getHeader("Idempotency-Key"))
                val req = JSONObject(post.body.readUtf8())
                assertEquals("你好", req.getString("input"))
                assertEquals("android-x", req.getString("session_id"))
                assertEquals(2, req.getJSONArray("conversation_history").length())
                assertFalse(req.has("messages"))
            }
        }
    }

    @Test fun noRedirectsOrRawErrorDisclosure() = runBlocking {
        MockWebServer().use { s ->
            s.enqueue(MockResponse().setResponseCode(302).setHeader("Location", s.url("/login")))
            s.enqueue(MockResponse().setResponseCode(401).setBody("sensitive content"))
            val e = runCatching { api.state(s.cfg(),s.ready().endpoint,"run_x") }.exceptionOrNull()
            assertTrue(e is Status && e.code == 302)
            assertEquals(1,s.requestCount)
            val next = runCatching { api.state(s.cfg(),s.ready().endpoint,"run_x") }.exceptionOrNull()
            assertTrue(next is Status && next.code == 401)
            assertFalse(next!!.readable().contains("sensitive"))
        }
    }

    @Test fun serviceUnavailableCannotReplayPost() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
            server.enqueue(body("""{"run_id":"would-be-a-duplicate"}"""))
            server.start()
            val failure = runCatching { api.create(server.cfg(), server.ready(), turns, "s", "r") }.exceptionOrNull()
            assertEquals(503, (failure as Status).code)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun oldServerModelsAndCompatibleChat() = runBlocking {
        MockWebServer().use { s ->
            s.enqueue(body(health))
            s.enqueue(MockResponse().setResponseCode(404))
            s.enqueue(body("""{"data":[{"id":"my-agent"}]}"""))
            s.enqueue(sse("data: {\"choices\":[{\"delta\":{\"content\":\"谢\"}}]}\n\ndata: [DONE]\n\n").throttleBody(3, 1, TimeUnit.MILLISECONDS))
            val cfg = s.cfg().copy(prompt = "assistant")
            val ready = api.choose(cfg)
            assertFalse(ready.runs)
            val parts = mutableListOf<Signal>()
            api.chat(cfg, ready, turns) { signal,_ -> parts.add(signal) }
            assertEquals(listOf(Signal.Text("谢"),Signal.Final(null)),parts)
            repeat(3) { s.takeRequest() }
            val post = s.takeRequest()
            val req = JSONObject(post.body.readUtf8())
            assertEquals("/v1/chat/completions",post.path)
            assertEquals("my-agent", req.getString("model"))
            assertTrue(req.getBoolean("stream"))
            assertEquals(4,req.getJSONArray("messages").length())
        }
    }

    @Test fun abruptEndKeepsPartialAndNeverReposts() = runBlocking {
        MockWebServer().use { s ->
            s.enqueue(sse("data: {\"choices\":[{\"delta\":{\"content\":\"half\"}}]}\n\n"))
            val parts = mutableListOf<Signal>()
            val err = runCatching { api.chat(s.cfg(),s.ready(),turns) { a,_ -> parts.add(a) } }
            assertTrue(err.exceptionOrNull() is IOException)
            assertEquals(listOf(Signal.Text("half")),parts)
            assertEquals(1,s.requestCount)
        }
    }

    @Test fun resumeSkipsDuplicatesAndUsesCanonicalFinal() = runBlocking {
        MockWebServer().use { s ->
            s.enqueue(sse("id: 1\ndata: {\"event\":\"message.delta\",\"delta\":\"old\"}\n\nid: 2\ndata: {\"event\":\"message.delta\",\"delta\":\"new\"}\n\nid: 3\ndata: {\"event\":\"run.completed\",\"output\":\"oldnew\"}\n\n"))
            val parts = mutableListOf<Signal>()
            api.watch(s.cfg(),s.ready().endpoint,"run_x",1) { a,_ -> parts.add(a) }
            assertEquals("1",s.takeRequest().getHeader("Last-Event-ID"))
            assertEquals(listOf(Signal.Text("new"),Signal.Final("oldnew")),parts)
        }
    }

    @Test fun cancellationClosesBlockingReader() = runBlocking {
        MockWebServer().use { s ->
            s.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val job = launch(Dispatchers.IO) { api.chat(s.cfg(),s.ready(),turns) { _,_ -> } }
            assertNotNull(s.takeRequest(5,TimeUnit.SECONDS))
            withTimeout(2000) { job.cancelAndJoin() }
            assertTrue(job.isCancelled)
        }
    }

    @Test fun localHistorySkipsApprovalsFailedTurnsAndPlaceholder() {
        fun row(id: String, role: String, content: String = id) = MessageEntity(id,"c",role,content,1L)
        val records = listOf(row("1","user"),row("2","assistant"),row("3","approval"),
            row("4","user"),row("5","assistant").copy(failure = "stopped"),row("6","user"),
            row("7","assistant","").copy(isStreaming = true))
        assertEquals(listOf("1","2","6"), makeHistory(records,"7").map { it.content })
    }
}
