package com.hermes.chat.data.remote

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.net.*
import javax.net.ssl.SSLException

enum class Route(val label: String) { AUTO("自动"), LAN("局域网"), TUNNEL("公网") }
enum class Protocol(val label: String) { AUTO("自动"), RUNS("长任务"), CHAT("兼容模式") }

/** The two addresses must point to the same Hermes installation. No secrets in toString(). */
data class Connection(
    val lan: String = "",
    val tunnel: String = "",
    val apiKey: String = "",
    val route: Route = Route.AUTO,
    val model: String = "",
    val prompt: String = "",
    val cfId: String = "",
    val cfSecret: String = "",
    val protocol: Protocol = Protocol.AUTO,
    val allowLanHttp: Boolean = false
) {
    override fun toString() = "Connection(route=$route, protocol=$protocol)"
    val configured get() = apiKey.isNotBlank() && (lan.isNotBlank() || tunnel.isNotBlank())

    fun candidates(selection: Route = route): List<Endpoint> {
        if (apiKey.isBlank()) throw Problem("请填写 Hermes API 密钥")
        if (!validHeader(apiKey)) throw Problem("API 密钥包含空格或不支持的字符")
        if (cfId.isBlank() != cfSecret.isBlank()) throw Problem("请补全 Cloudflare 的 ID 和 Secret")
        if (cfId.isNotBlank() && (!validHeader(cfId) || !validHeader(cfSecret))) {
            throw Problem("Cloudflare 凭据中有无效字符")
        }
        if (cfId.isNotBlank() && tunnel.isBlank()) throw Problem("请先填写公网域名")
        val result = mutableListOf<Endpoint>()
        if (selection != Route.TUNNEL && lan.isNotBlank()) {
            val local = endpoint(lan, Route.LAN)
            if (!local.base.isHttps && !allowLanHttp) throw Problem("请确认仅在可信局域网中使用 HTTP")
            result.add(local)
        }
        if (selection != Route.LAN && tunnel.isNotBlank()) result.add(endpoint(tunnel, Route.TUNNEL))
        if (result.isEmpty()) throw Problem(when (selection) {
            Route.AUTO -> "请至少填写一个地址"
            Route.LAN -> "请先填写局域网地址"
            Route.TUNNEL -> "请先填写公网域名"
        })
        return result
    }

    fun validated(): Connection {
        candidates(Route.AUTO)
        candidates()
        return this
    }

    private fun validHeader(s: String) = s.length <= 8192 && s.all { it.code in 33..126 }
}

data class Endpoint(val base: HttpUrl, val route: Route) {
    fun url(vararg path: String): HttpUrl = base.newBuilder().apply {
        path.forEach { addPathSegment(it) }
    }.build()
    override fun toString() = route.label
}
data class Ready(
    val endpoint: Endpoint, val runs: Boolean, val models: List<String>, val latency: Long,
    val resumable: Boolean = false
)

private val apiSuffix = Regex("/(v1(/(chat/completions|runs|models|capabilities|responses))?|chat/completions)$")

fun endpoint(input: String, route: Route): Endpoint {
    val raw = input.trim().trimEnd('/')
    if (raw.isBlank() || raw.contains('\\') || raw.any { it.isWhitespace() || it.isISOControl() }) {
        throw Problem("请检查${route.label}地址格式")
    }
    val scheme = if (route == Route.LAN) "http" else "https"
    val address = if ("://" in raw) raw else "$scheme://$raw"
    val url = address.toHttpUrlOrNull() ?: throw Problem("${route.label}地址无效，请检查域名和端口")
    if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null ||
        url.fragment != null || '@' in address.substringAfter("://").substringBefore('/')) {
        throw Problem("地址中不能包含登录信息、查询参数或锚点")
    }
    if (route == Route.TUNNEL && !url.isHttps) throw Problem("公网必须使用 HTTPS，请填写 Tunnel 域名")
    if (!url.isHttps && !localHost(url.host)) {
        throw Problem("HTTP 仅限内网 IP 或 .local 主机，公网请使用 HTTPS")
    }
    val path = url.encodedPath.trimEnd('/').replace(apiSuffix, "")
    val builder = url.newBuilder().encodedPath("$path/v1")
    if (route == Route.LAN && "://" !in raw && url.port == 80 &&
        !Regex(".*:\\d+$").matches(raw.substringBefore('/'))) builder.port(8642)
    return Endpoint(builder.build(), route)
}

internal fun localHost(host: String): Boolean {
    if (host == "localhost" || host.endsWith(".local")) return true
    if (':' in host) return runCatching { privateAddress(InetAddress.getByName(host)) }.getOrDefault(false)
    val parts = host.split(".")
    if (parts.size != 4 || parts.any { it.isEmpty() || it.length > 3 || it.any { c -> c !in '0'..'9' } ||
            it.toInt() !in 0..255 || (it.length > 1 && it.startsWith('0')) }) return false
    return privateAddress(InetAddress.getByAddress(parts.map { it.toInt().toByte() }.toByteArray()))
}

internal fun privateAddress(ip: InetAddress): Boolean {
    if (ip.isLoopbackAddress || ip.isSiteLocalAddress || ip.isLinkLocalAddress) return true
    val b = ip.address
    return when (ip) {
        is Inet4Address -> b[0].toInt() == 100 && (b[1].toInt() and 0xff) in 64..127
        is Inet6Address -> b[0].toInt() and 0xfe == 0xfc
        else -> false
    }
}

open class Problem(val human: String) : IOException(human)
internal class StreamClosed : Problem("回复中途断开")

/** Only for safe reads. Never used to replay a prompt, tool action, approval or stop. */
internal fun IOException.temporaryForRead(): Boolean = when (this) {
    is Status -> code in setOf(408, 425, 429) || code in 500..599
    is StreamClosed -> true
    is Problem, is UnknownServiceException, is javax.net.ssl.SSLHandshakeException,
    is javax.net.ssl.SSLPeerUnverifiedException -> false
    else -> true
}
/** A proxied origin error also carries cf-ray. Use the challenge or the error
 * envelope as well, and never include raw headers or server text in a message. */
internal fun Response.status(route: Route): Status {
    if (route != Route.TUNNEL || code !in setOf(401, 403)) return Status(code, route)
    val challenge = header("WWW-Authenticate").orEmpty()
    val edge = header("cf-ray") != null
    val body = runCatching { JSONObject(peekBody(4096L).string()) }.getOrNull()
    val hint = when {
        challenge.contains("cloudflareaccess.com", true) || challenge.contains("/cdn-cgi/access/", true) ||
            header("cf-mitigated") != null -> "请检查 Cloudflare Access 服务令牌和访问策略"
        body?.has("error") == true || challenge.startsWith("Bearer ", true) ->
            "Hermes 验证失败，请检查 API 密钥"
        edge && body?.optString("message")?.contains("unauthorized", true) == true ->
            "Cloudflare Access 验证失败，请检查 Client ID 和 Secret"
        edge && header("Content-Type").orEmpty().contains("text/html", true) ->
            "Cloudflare 拒绝访问，请检查 Access 和安全规则"
        else -> null
    }
    return Status(code, route, hint)
}

class Status(val code: Int, route: Route, hint: String? = null) : Problem(hint ?: when (code) {
    401, 403 -> if (route == Route.TUNNEL) "验证失败，请检查 Cloudflare Access 和 Hermes API 密钥（$code）"
        else "Hermes 验证失败，请检查 API 密钥"
    in 300..399 -> if (route == Route.TUNNEL) "地址被重定向，请检查 Cloudflare Access 或域名" else "地址被重定向，请填写最终 API 地址"
    404, 405 -> "找不到 API，请检查端口、路径和 API Server"
    409 -> "任务状态已变化，或该会话仍有任务在执行"
    413 -> "内容太大，请减少附件或缩短消息"
    429 -> "请求过于频繁，请稍后再试"
    502, 503, 504, 520, 521, 522, 523, 524, 530 -> if (route == Route.TUNNEL) "隧道或小主机没有响应（$code）" else "小主机暂时无法服务（$code）"
    400, 422 -> "请求被拒绝，请检查模型和附件格式（$code）"
    else -> "Hermes 请求失败（$code）"
})

/** Never expose transport exceptions, server bodies, keys, hosts or prompts to UI or logs. */
fun Throwable.readable(): String = when (this) {
    is Problem -> human
    is javax.net.ssl.SSLPeerUnverifiedException -> "HTTPS 证书验证失败，请检查域名和证书"
    is SSLException -> if (generateSequence<Throwable>(this) { it.cause }.take(5).any { it is java.security.cert.CertificateException })
        "HTTPS 证书验证失败，请检查域名和证书" else "HTTPS 连接中断，请检查网络后重试"
    is java.io.InterruptedIOException -> "等待超时，请检查当前网络"
    is java.net.ProtocolException -> "网关协议异常，请确认目标是 API Server"
    is java.io.EOFException -> "连接被关闭，请检查代理或服务器"
    is UnknownServiceException -> "系统未允许此 HTTP 连接，请改用 HTTPS"
    is UnknownHostException -> "找不到主机，请检查地址和网络"
    is ConnectException, is NoRouteToHostException -> "无法连接，请检查小主机、端口和当前网络"
    is SocketException -> if (message?.contains("EPERM") == true || message?.contains("EACCES") == true)
        "系统拦截了网络连接，请在应用权限中允许联网" else "网络连接意外中断"
    is IOException -> "连接中断，请检查网络后重试"
    else -> "未能完成操作，请稍后再试"
}

internal fun Throwable.diagnostic(): String = when (this) {
    is Status -> "http-$code"
    is Problem -> when {
        human.contains("健康") -> "health"
        human.contains("网页") -> "html"
        human.contains("密钥") -> "key-format"
        human.contains("地址") -> "address"
        else -> "protocol"
    }
    is SSLException -> "tls"
    is UnknownHostException -> "dns"
    is java.io.InterruptedIOException -> "timeout"
    is UnknownServiceException -> "policy"
    is ConnectException -> "connect"
    is java.io.EOFException -> "eof"
    is SocketException -> when {
        message?.contains("EPERM") == true || message?.contains("EACCES") == true -> "permission"
        message?.contains("reset", true) == true -> "reset"
        else -> "socket"
    }
    is IOException -> "io"
    else -> "other"
}
