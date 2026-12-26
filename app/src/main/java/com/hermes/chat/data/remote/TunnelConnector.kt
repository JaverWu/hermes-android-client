package com.hermes.chat.data.remote

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetAddress
import java.net.Inet6Address
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal const val TUNNEL_BUDGET_MS = 30_000L

/** Keep the system's first family, then alternate. No IP or resolver is hardcoded. */
internal fun interleave(answers: List<InetAddress>): List<InetAddress> {
    val unique = answers.distinct()
    if (unique.size < 2) return unique
    val v6First = unique.first() is Inet6Address
    val (first, second) = unique.partition { (it is Inet6Address) == v6First }
    return buildList {
        for (i in 0 until maxOf(first.size, second.size)) {
            first.getOrNull(i)?.let(::add)
            second.getOrNull(i)?.let(::add)
        }
    }
}

/**
 * Only the idempotent capability/model checks may overlap. Each attempt needs
 * its own pool or OkHttp may multiplex both checks onto one stalled HTTP/2 socket.
 * All subsequent requests use the successful pool, including the original TLS
 * hostname, proxy settings, certificate checks and the one-shot write policy.
 */
internal class TunnelConnector(
    private val base: OkHttpClient,
    private val network: () -> Long,
    private val now: () -> Long = { System.nanoTime() / 1_000_000L },
    private val budgetMs: Long = TUNNEL_BUDGET_MS,
    private val staggerMs: List<Long> = listOf(900, 2_000, 4_000)
) {
    private class Hit(val cfg: Connection, val ready: Ready, val index: Int, val at: Long)
    private inner class Paths(val id: Long) {
        val mutex = Mutex()
        val hit = AtomicReference<Hit?>()
        val clients = List(staggerMs.size + 1) { index ->
            base.newBuilder().connectionPool(ConnectionPool(2, 45, TimeUnit.SECONDS))
                .connectTimeout(15, TimeUnit.SECONDS)
                .dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        val ips = interleave(base.dns.lookup(hostname))
                        if (ips.isEmpty()) return ips
                        val start = index % ips.size
                        return ips.drop(start) + ips.take(start)
                    }
                }).build()
        }

        fun recent(cfg: Connection): Ready? = hit.get()?.takeIf {
            it.cfg == cfg && now() - it.at in 0 until 30_000L
        }?.ready
    }

    private var current: Paths? = null
    @Synchronized private fun paths(): Paths {
        val id = network()
        return current?.takeIf { it.id == id } ?: Paths(id).also { current = it }
    }

    fun cached(cfg: Connection): Ready? = paths().recent(cfg)
    fun client(ep: Endpoint): OkHttpClient {
        val paths = paths()
        val hit = paths.hit.get()?.takeIf { it.ready.endpoint == ep }
        return paths.clients[hit?.index ?: 0]
    }

    fun forget(ep: Endpoint, client: OkHttpClient) {
        val paths = paths()
        val hit = paths.hit.get() ?: return
        if (hit.ready.endpoint == ep && paths.clients[hit.index] === client) {
            paths.hit.compareAndSet(hit, null)
        }
    }

    suspend fun probe(
        cfg: Connection, ep: Endpoint, reuse: Boolean, check: suspend (OkHttpClient) -> Ready
    ): Ready {
        val start = now()
        return withTimeoutOrNull(budgetMs) {
            val paths = paths()
            paths.mutex.withLock {
                if (reuse) paths.recent(cfg)?.takeIf { it.endpoint == ep }?.let { return@withLock it }
                val previous = paths.hit.get()?.takeIf { it.ready.endpoint == ep }
                // A failed or cancelled live test must not leave an older success available.
                paths.hit.compareAndSet(previous, null)
                val winner = race(paths.clients, previous?.index ?: 0, check)
                if (paths.id != network()) throw IOException("network changed")
                val ready = winner.second.copy(latency = now() - start)
                paths.hit.set(Hit(cfg, ready, winner.first, now()))
                ready
            }
        } ?: throw SocketTimeoutException()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun race(
        clients: List<OkHttpClient>, preferred: Int, check: suspend (OkHttpClient) -> Ready
    ): Pair<Int, Ready> = coroutineScope {
        val results = Channel<Result<Pair<Int, Ready>>>(clients.size)
        val jobs = mutableListOf<Job>()
        fun attempt() {
            val index = (preferred + jobs.size) % clients.size
            jobs.add(launch(Dispatchers.IO) {
                try {
                    results.send(Result.success(index to check(clients[index])))
                } catch (e: IOException) {
                    ensureActive()
                    results.send(Result.failure(e))
                }
            })
        }
        attempt()
        var failures = 0
        var winner: Pair<Int, Ready>? = null
        try {
            while (winner == null) {
                val wait = staggerMs.getOrNull(jobs.size - 1)
                val result = select<Result<Pair<Int, Ready>>?> {
                    results.onReceive { it }
                    if (wait != null) onTimeout(wait) { null }
                }
                if (result == null) {
                    attempt()
                    continue
                }
                if (result.isSuccess) {
                    winner = result.getOrThrow()
                    continue
                }
                val failure = result.exceptionOrNull() as IOException
                // An HTTP reply is definitive for this check, including 401/403 and rate limits.
                if (failure is Status || !failure.temporaryForRead() || ++failures == clients.size) throw failure
                if (jobs.size < clients.size) attempt()
            }
            winner
        } finally {
            jobs.forEach { it.cancel() }
        }
    }
}
