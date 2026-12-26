package com.hermes.chat.data.remote

import com.hermes.chat.data.model.ApprovalRequest
import com.hermes.chat.data.model.ChatMessage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

class HermesApi(client: OkHttpClient = OkHttpClient(), network: () -> Long = { 0L }) {
    private val remote = client.newBuilder()
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(110, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS).build()

    private val local = remote.newBuilder().proxy(Proxy.NO_PROXY)
        .dns(object : Dns {
            override fun lookup(hostname: String) =
                Dns.SYSTEM.lookup(hostname).filter(::privateAddress).ifEmpty { throw UnknownHostException() }
        }).build()

    private val tunnel = TunnelConnector(remote, network)

    private fun http(ep: Endpoint) = when {
        ep.route == Route.TUNNEL -> tunnel.client(ep)
        !ep.base.isHttps -> local
        else -> remote
    }

    private fun request(cfg: Connection, ep: Endpoint, vararg path: String): Request.Builder =
        Request.Builder().url(ep.url(*path)).header("Accept", "application/json")
            .header("Authorization", "Bearer ${cfg.apiKey}").apply {
                if (ep.route == Route.TUNNEL && cfg.cfId.isNotBlank()) {
                    header("CF-Access-Client-Id", cfg.cfId)
                    header("CF-Access-Client-Secret", cfg.cfSecret)
                }
            }

    // Cancel the socket immediately, including while a blocking stream read is waiting for data.
    private suspend fun <T> execute(
        ep: Endpoint, req: Request, timeoutMs: Long = 0, reconnect: Flow<Long>? = null,
        probeClient: OkHttpClient? = null, use: suspend (Response) -> T
    ): T = withContext(Dispatchers.IO) {
        val client = probeClient ?: http(ep)
        val call = client.newCall(req)
        if (timeoutMs > 0) call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
        check(reconnect == null || req.method == "GET")
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                // Only a read-only run event stream receives this signal. Interrupting its
                // socket leaves the owner coroutine and any in-progress Room write intact.
                if (reconnect == null) awaitCancellation() else reconnect.first()
            } finally { call.cancel() }
        }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw response.status(ep.route)
                if (response.header("Content-Type").orEmpty().contains("text/html", true)) {
                    throw Problem(if (ep.route == Route.TUNNEL) "收到网页，请确认 Tunnel 指向 API Server 并检查 Access"
                        else "收到网页，请使用 API Server 端口")
                }
                use(response)
            }
        } catch (e: IOException) {
            // OkHttp wakes a cancelled blocking read with SocketException. Keep coroutine cancellation
            // distinct, so the engine can stop the remote run and avoid a spurious network error.
            currentCoroutineContext().ensureActive()
            if (probeClient == null && ep.route == Route.TUNNEL) tunnel.forget(ep, client)
            throw e
        } finally {
            watcher.cancel()
        }
    }

    private fun Response.json(limit: Long = 4_194_304): JSONObject {
        val body = body ?: throw Problem("服务器没有返回数据")
        val source = body.source()
        if (source.request(limit + 1)) throw Problem("服务器返回的数据过大")
        return runCatching { JSONObject(source.readUtf8()) }.getOrElse {
            throw Problem("回复格式不正确，请确认连接的是 Hermes API Server")
        }
    }

    // Prevent transparent retries (including a 503 Retry-After: 0) for requests that may run tools.
    private fun JSONObject.body(): RequestBody {
        val delegate = toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        if (delegate.contentLength() > 9_990_000L) throw Problem("消息和附件合计过大，请拆分发送")
        return object : RequestBody() {
            override fun contentType() = delegate.contentType()
            override fun contentLength() = delegate.contentLength()
            override fun writeTo(sink: okio.BufferedSink) = delegate.writeTo(sink)
            override fun isOneShot() = true
        }
    }

    /** Probe without a prompt. An unreachable endpoint can fall back BEFORE the first POST only. */
    suspend fun choose(cfg: Connection, fastLan: Boolean = true, reuse: Boolean = true): Ready {
        val candidates = cfg.candidates()
        // Explicitly testing both routes must not make AUTO bypass a healthy LAN.
        if (reuse && candidates.first().route == Route.TUNNEL) tunnel.cached(cfg)?.let { return it }
        var last: IOException? = null
        for (ep in candidates) {
            try {
                return checkEndpoint(cfg, ep, fastLan && ep.route == Route.LAN && candidates.size > 1, reuse)
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                last = e
            }
        }
        throw last ?: Problem("尚未设置连接")
    }

    // An explicit test must always make a request, even if the previous one just succeeded.
    suspend fun probe(cfg: Connection, ep: Endpoint, fast: Boolean = false): Ready =
        checkEndpoint(cfg, ep, fast, reuse = false)

    private suspend fun checkEndpoint(cfg: Connection, ep: Endpoint, fast: Boolean, reuse: Boolean): Ready {
        if (ep.route == Route.TUNNEL) return tunnel.probe(cfg, ep, reuse) { client ->
            discover(cfg, ep, TUNNEL_BUDGET_MS, client)
        }
        if (fast) return withTimeoutOrNull(1500L) { discover(cfg, ep, 1500L) }
            ?: throw java.net.SocketTimeoutException()
        return discover(cfg, ep, 8000L)
    }

    private suspend fun discover(cfg: Connection, ep: Endpoint, timeout: Long, client: OkHttpClient? = null): Ready {
        val started = System.nanoTime()
        // Do not present a bearer token to a random host on a different Wi-Fi network.
        // A public health response is a compatibility check, not TLS authentication.
        if (!ep.base.isHttps) {
            val health = Request.Builder().url(ep.url("health")).build()
            val check = try {
                execute(ep, health, timeout) { it.json(65536) }
            } catch (e: Status) {
                if (e.code != 404) throw e
                execute(ep, Request.Builder().url(ep.base.newBuilder()
                    .removePathSegment(ep.base.pathSize - 1).addPathSegment("health").build()).build(), timeout) { it.json(65536) }
            }
            if (check.str("platform") != "hermes-agent" || check.str("status") !in listOf("ok", "healthy")) {
                throw Problem("局域网设备未通过 Hermes 健康检查，未发送密钥")
            }
        }
        val cap = try {
            execute(ep, request(cfg, ep, "capabilities").build(), timeout, probeClient = client) { it.json(524288) }
        } catch (e: Status) {
            if (e.code != 404 && e.code != 405) throw e
            null
        }
        val features = cap?.optJSONObject("features")
        val models = if (cap?.str("platform") == "hermes-agent" && cap.str("model").isNotBlank()) {
            listOf(cap.str("model"))
        } else {
            val array = execute(ep, request(cfg, ep, "models").build(), timeout, probeClient = client) {
                it.json(1_048_576).optJSONArray("data")
            } ?: throw Problem("未识别到模型列表，请检查 API 地址")
            (0 until array.length()).mapNotNull { array.optJSONObject(it)?.str("id") }.filter(String::isNotBlank)
        }
        if (models.isEmpty()) throw Problem("服务在线，但没有可用模型")
        val runs = features?.optBoolean("run_submission") == true && features.optBoolean("run_events_sse")
                && features.optBoolean("run_status")
        return Ready(ep, runs, models, (System.nanoTime() - started) / 1_000_000,
            features?.optJSONObject("runs_idempotency")?.optBoolean("supported") == true)
    }

    suspend fun create(
        cfg: Connection, ready: Ready, turns: List<ChatMessage>, session: String, requestId: String
    ): String {
        val payload = runBody(cfg, ready, turns, session)
        val req = request(cfg, ready.endpoint, "runs").header("Idempotency-Key", requestId)
            .post(payload.body()).build()
        val result = execute(ready.endpoint, req, 60_000) { it.json() }
        return result.str("run_id").ifEmpty { result.str("id") }.checkedId()
    }

    suspend fun state(cfg: Connection, ep: Endpoint, run: String): JSONObject {
        val req = request(cfg, ep, "runs", run.checkedId()).build()
        return execute(ep, req, if (ep.route == Route.TUNNEL) TUNNEL_BUDGET_MS else 15_000L) { it.json() }
    }

    suspend fun stop(cfg: Connection, ep: Endpoint, run: String) {
        val req = request(cfg, ep, "runs", run.checkedId(), "stop").post(JSONObject().body()).build()
        execute(ep, req, 8000) { Unit }
    }

    suspend fun answer(cfg: Connection, ep: Endpoint, ask: ApprovalRequest, answer: String) {
        val clarify = ask.kind == "clarify"
        if (answer.isBlank() || (!clarify && (answer !in ask.options || answer !in setOf("once", "session", "deny")))) {
            throw Problem("此选项已不可用")
        }
        val data = JSONObject().put(if (clarify) "answer" else "choice", answer)
        if (ask.id.isNotBlank()) data.put("request_id", ask.id)
        val req = request(cfg, ep, "runs", ask.run.checkedId(), if (clarify) "clarify" else "approval")
            .post(data.body()).build()
        execute(ep, req, 12000) { Unit }
    }

    suspend fun watch(
        cfg: Connection, ep: Endpoint, run: String, seq: Long, reconnect: Flow<Long>? = null,
        emit: suspend (Signal, Long?) -> Unit
    ) {
        val req = request(cfg, ep, "runs", run.checkedId(), "events").apply {
            if (seq >= 0) header("Last-Event-ID", seq.toString())
        }.header("Accept", "text/event-stream").build()
        stream(ep, req, run, seq, emit, reconnect)
    }

    suspend fun chat(
        cfg: Connection, ready: Ready, turns: List<ChatMessage>, emit: suspend (Signal, Long?) -> Unit
    ) {
        val req = request(cfg, ready.endpoint, "chat", "completions")
            .header("Accept", "text/event-stream")
            .post(chatBody(cfg, ready, turns).body()).build()
        stream(ready.endpoint, req, "", -1, emit)
    }

    private suspend fun stream(
        ep: Endpoint, req: Request, run: String, from: Long, emit: suspend (Signal, Long?) -> Unit,
        reconnect: Flow<Long>? = null
    ) {
        execute(ep, req, reconnect = reconnect) { response ->
            var terminal = false
            var seq = from
            suspend fun record(frame: Frame): Boolean {
                currentCoroutineContext().ensureActive()
                val n = frame.seq ?: if (run.isNotBlank()) runCatching {
                    (JSONObject(frame.data).opt("seq") as? Number)?.toLong()
                }.getOrNull() else null
                if (n != null && n <= seq) return true
                if (n != null) seq = n
                val signals = Wire.parse(frame, run)
                for ((i, signal) in signals.withIndex()) {
                    emit(signal, n.takeIf { i == signals.lastIndex })
                    if (signal is Signal.Final || signal is Signal.Failure) {
                        terminal = true
                        return false
                    }
                }
                return true
            }
            if (run.isEmpty() && response.header("Content-Type").orEmpty().contains("application/json", true)) {
                val json = response.json()
                record(Frame("", json.toString(), null))
                if (!terminal && json.optJSONArray("choices")?.optJSONObject(0)?.has("message") == true) {
                    emit(Signal.Final(null), null)
                    terminal = true
                }
            } else {
                val body = response.body ?: throw Problem("服务未返回消息")
                frames(body.source(), ::record)
            }
            if (!terminal) throw StreamClosed()
        }
    }
}

internal fun runBody(cfg: Connection, ready: Ready, turns: List<ChatMessage>, session: String): JSONObject =
    JSONObject().apply {
        put("model", cfg.model.ifBlank { ready.models.first() })
        put("session_id", session)
        put("input", turns.last().content)
        if (cfg.prompt.isNotBlank()) put("instructions", cfg.prompt)
        val previous = turns.dropLast(1)
        if (previous.isNotEmpty()) put("conversation_history", JSONArray().apply {
            previous.forEach { put(JSONObject().put("role", it.role).put("content", it.content)) }
        })
    }

internal fun chatBody(cfg: Connection, ready: Ready, turns: List<ChatMessage>): JSONObject =
    JSONObject().apply {
        put("model", cfg.model.ifBlank { ready.models.first() })
        put("stream", true)
        put("messages", JSONArray().apply {
            if (cfg.prompt.isNotBlank()) put(JSONObject().put("role", "system").put("content", cfg.prompt))
            for (turn in turns) {
                val item = JSONObject().put("role", turn.role)
                if (turn.attachments.isEmpty()) item.put("content", turn.content)
                else {
                    val parts = JSONArray()
                    if (turn.content.isNotBlank()) parts.put(JSONObject().put("type", "text").put("text", turn.content))
                    for (file in turn.attachments) {
                        parts.put(JSONObject().put("type", "image_url")
                            .put("image_url", JSONObject().put("url", file.dataUri())))
                    }
                    item.put("content", parts)
                }
                put(item)
            }
        })
    }
