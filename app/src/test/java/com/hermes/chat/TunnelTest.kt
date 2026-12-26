package com.hermes.chat

import com.hermes.chat.data.model.ChatMessage
import com.hermes.chat.data.remote.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.*
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.net.InetAddress
import java.net.SocketTimeoutException

class TunnelTest {
    private val features = """{"platform":"hermes-agent","model":"hermes-agent","features":{"run_events_sse":true,"run_submission":true,"run_status":true}}"""
    private fun ok() = MockResponse().setHeader("Content-Type", "application/json").setBody(features)
    private fun stall() = MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
    private val turns = listOf(ChatMessage("user", "synthetic"))

    private fun fixture(test: suspend (MockWebServer, OkHttpClient, Connection) -> Unit) = runBlocking {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val server = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val tls = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(tls.sslSocketFactory(), tls.trustManager).build()
        MockWebServer().use { s ->
            s.useHttps(server.sslSocketFactory(), false)
            val cfg = Connection(tunnel = s.url("/gate").toString(), route = Route.TUNNEL,
                apiKey = "test-only", cfId = "lab-id", cfSecret = "lab-secret")
            test(s, client, cfg)
        }
    }

    @Test fun slowFirstPathUsesAnotherSocketThenSendsExactlyOnce() = fixture { s, client, cfg ->
        s.enqueue(stall())
        s.enqueue(ok())
        s.enqueue(MockResponse().setResponseCode(202).setBody("""{"run_id":"run_ok"}"""))
        val api = HermesApi(client)
        val ready = withTimeout(5500) { api.choose(cfg) }
        assertTrue(ready.runs)
        assertEquals("run_ok", api.create(cfg, ready, turns, "session", "one"))
        repeat(2) { assertEquals("GET /gate/v1/capabilities HTTP/1.1", s.takeRequest().requestLine) }
        val post = s.takeRequest()
        assertEquals("POST", post.method)
        assertEquals(1, post.sequenceNumber)
        assertEquals("one", post.getHeader("Idempotency-Key"))
        assertEquals(3, s.requestCount)
    }

    @Test fun foregroundAndSendShareProbeButManualCheckIsLive() = fixture { s, client, cfg ->
        repeat(5) { s.enqueue(ok().setHeadersDelay(80, TimeUnit.MILLISECONDS)) }
        val api = HermesApi(client)
        coroutineScope { List(2) { async { api.choose(cfg) } }.awaitAll() }
        api.choose(cfg)
        assertEquals(1, s.requestCount)
        api.probe(cfg, cfg.candidates().single())
        assertEquals(2, s.requestCount)
        api.choose(cfg.copy(cfSecret = "rotated"))
        api.choose(cfg.copy(cfSecret = "rotated", apiKey = "changed"))
        assertEquals(4, s.requestCount)
    }

    @Test fun aSlowButReachableOriginCanAnswerAfterEightSeconds() = fixture { s, client, cfg ->
        repeat(4) { s.enqueue(ok().setHeadersDelay(8500, TimeUnit.MILLISECONDS)) }
        val ready = withTimeout(20_000) { HermesApi(client).choose(cfg) }
        assertTrue(ready.latency >= 8_000)
        assertTrue(ready.runs)
        assertTrue(s.requestCount in 1..4)
        repeat(s.requestCount) { assertEquals("GET", s.takeRequest().method) }
    }

    @Test fun livePublicCheckDoesNotOverrideAutoLanPriority() = fixture { s, client, cfg ->
        MockWebServer().use { lan ->
            lan.enqueue(MockResponse().setBody("""{"platform":"hermes-agent","status":"ok"}"""))
            lan.enqueue(ok())
            s.enqueue(ok())
            val auto = cfg.copy(route = Route.AUTO, lan = lan.url("/").toString(), allowLanHttp = true)
            val api = HermesApi(client)
            api.probe(auto, auto.candidates(Route.TUNNEL).single())
            assertEquals(Route.LAN, api.choose(auto).endpoint.route)
            assertEquals(2, lan.requestCount)
            assertEquals(1, s.requestCount)
        }
    }

    @Test fun aDeadIpv6LoopbackFallsBackToIpv4WithOriginalTlsHost() = runBlocking {
        val host = "probe.invalid"
        val cert = HeldCertificate.Builder().addSubjectAlternativeName(host).build()
        val server = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val tls = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val v4 = InetAddress.getByName("127.0.0.1")
        val v6 = InetAddress.getByName("::1")
        val tried = java.util.concurrent.CopyOnWriteArrayList<InetAddress>()
        val client = OkHttpClient.Builder().sslSocketFactory(tls.sslSocketFactory(), tls.trustManager)
            .proxy(java.net.Proxy.NO_PROXY)
            .dns(object : okhttp3.Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    assertEquals(host, hostname)
                    return listOf(v6, v4)
                }
            }).eventListener(object : okhttp3.EventListener() {
                override fun connectStart(call: okhttp3.Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy) {
                    tried.add(inetSocketAddress.address)
                }
            }).build()
        MockWebServer().use { s ->
            s.useHttps(server.sslSocketFactory(), false)
            s.start(v4, 0)
            s.enqueue(ok())
            val cfg = Connection(tunnel = "https://$host:${s.port}", apiKey = "test")
            assertTrue(HermesApi(client).choose(cfg).runs)
            assertEquals(listOf(v6, v4), tried.toList())
            val request = s.takeRequest()
            // HTTP/2 encodes the original host and port in :authority.
            assertEquals("$host:${s.port}", request.getHeader(":authority") ?: request.getHeader("Host"))
        }
    }

    @Test fun authenticationDenialsAreDefinitiveAndRedacted() = fixture { s, client, cfg ->
        val api = HermesApi(client)
        val ep = cfg.candidates().single()
        s.enqueue(MockResponse().setResponseCode(401).setHeader("cf-ray", "fixture")
            .setBody("""{"message":"Unauthorized","private":"lab-secret"}"""))
        s.enqueue(MockResponse().setResponseCode(401).setHeader("cf-ray", "fixture")
            .setBody("""{"error":{"message":"invalid API key","private":"test-only"}}"""))
        for (expected in listOf("Cloudflare Access", "Hermes")) {
            val e = runCatching { api.probe(cfg, ep) }.exceptionOrNull()
            assertTrue(e is Status && e.code == 401)
            assertTrue(e!!.readable().contains(expected))
            assertFalse(e.readable().contains("secret"))
            assertFalse(e.readable().contains("test-only"))
        }
        assertEquals(2, s.requestCount)
    }

    @Test fun orderPreservesSystemPreferenceAndWorksOnSingleStack() {
        val v4 = InetAddress.getByName("192.0.2.1")
        val v4b = InetAddress.getByName("192.0.2.2")
        val v6 = InetAddress.getByName("2001:db8::1")
        val v6b = InetAddress.getByName("2001:db8::2")
        assertEquals(listOf(v4, v6, v4b, v6b), interleave(listOf(v4, v4b, v6, v6b, v4)))
        assertEquals(listOf(v6, v4, v6b), interleave(listOf(v6, v6b, v4)))
        assertEquals(listOf(v4, v4b), interleave(listOf(v4, v4b)))
        assertEquals(listOf(v6), interleave(listOf(v6)))
    }

    @Test fun aDifferentNetworkCannotReuseOldConnectionOrReadiness() = fixture { s, client, cfg ->
        var networkId = 23L
        val api = HermesApi(client, network = { networkId })
        repeat(3) { s.enqueue(ok()) }
        api.choose(cfg)
        api.choose(cfg)
        networkId = 24L
        api.choose(cfg)
        assertEquals(2, s.requestCount)
        repeat(2) { assertEquals(0, s.takeRequest().sequenceNumber) }
    }

    @Test fun oneBudgetForAllPathsAndCancellationClosesEveryAttempt() = runBlocking {
        val cfg = Connection(tunnel = "https://test.invalid", apiKey = "test")
        val ep = cfg.candidates().single()
        val paths = TunnelConnector(OkHttpClient(), { 1L }, budgetMs = 550, staggerMs = listOf(30, 30))
        val started = AtomicInteger()
        val ended = AtomicInteger()
        suspend fun probe() = paths.probe(cfg, ep, reuse = true) {
            started.incrementAndGet()
            try { awaitCancellation() } finally { ended.incrementAndGet() }
        }
        val failure = runCatching { probe() }.exceptionOrNull()
        assertTrue(failure is SocketTimeoutException)
        assertEquals(3, started.get())
        assertEquals(started.get(), ended.get())
        val pending = launch { probe() }
        withTimeout(1500) { while (started.get() == 3) delay(5) }
        pending.cancelAndJoin()
        assertEquals(started.get(), ended.get())
        assertNull(paths.cached(cfg))
    }

    @Test fun warmReadinessExpiresAndHttpFailureInvalidatesIt() = runBlocking {
        var time = 42L
        val cfg = Connection(tunnel = "https://test.invalid", apiKey = "test")
        val ep = cfg.candidates().single()
        val paths = TunnelConnector(OkHttpClient(), { 1L }, now = { time })
        var attempts = 0
        suspend fun connect() = paths.probe(cfg, ep, reuse = true) {
            attempts++
            Ready(ep, true, listOf("test"), 0)
        }
        connect()
        time += 29_999
        connect()
        assertEquals(1, attempts)
        time++
        connect()
        assertEquals(2, attempts)
        val failure = runCatching { paths.probe(cfg, ep, reuse = false) { throw Status(429, Route.TUNNEL) } }
        assertEquals(429, (failure.exceptionOrNull() as Status).code)
        assertNull(paths.cached(cfg))
    }

    @Test fun losingAnAcknowledgementNeverRepeatsThePrompt() = fixture { s, client, cfg ->
        s.enqueue(ok())
        s.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        s.enqueue(MockResponse().setBody("""{"run_id":"should-never-run"}"""))
        val api = HermesApi(client)
        val ready = api.choose(cfg)
        val failed = runCatching { api.create(cfg, ready, turns, "session", "one") }
        assertTrue(failed.isFailure)
        assertEquals(2, s.requestCount)
        assertEquals("GET", s.takeRequest().method)
        assertEquals("POST", s.takeRequest().method)
    }
}
