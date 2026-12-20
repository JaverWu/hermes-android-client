package com.hermes.chat.data.remote

import com.hermes.chat.data.model.ApprovalRequest
import com.hermes.chat.data.model.ToolCall
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject

sealed interface Signal {
    data class Text(val text: String) : Signal
    data class Note(val text: String, val replace: Boolean = false) : Signal
    data class Progress(val text: String) : Signal
    data class Tool(val tool: ToolCall) : Signal
    data class Ask(val request: ApprovalRequest) : Signal
    data object Answered : Signal
    data class Final(val output: String?, val session: String = "") : Signal
    data class Failure(val reason: String, val partial: String? = null) : Signal
}

internal fun JSONObject.str(field: String) = opt(field) as? String ?: ""
internal fun JSONObject.strings(key: String): List<String> {
    val a = optJSONArray(key) ?: return emptyList()
    return List(a.length()) { a.opt(it) as? String ?: "" }.filter(String::isNotBlank)
}

private val runPattern = Regex("[A-Za-z0-9._:-]{1,200}")
fun String.checkedId(): String = takeIf { runPattern.matches(it) && it != "." && it != ".." }
    ?: throw Problem("服务器返回了无效的任务标识")

data class Frame(val name: String, val data: String, val seq: Long?)

/** Assemble complete SSE records. Preserve whitespace inside tokens and join multiline data fields. */
suspend fun frames(source: BufferedSource, emit: suspend (Frame) -> Boolean) {
    var event = ""
    var seq: Long? = null
    val data = StringBuilder()
    var first = true
    var hasData = false
    while (true) {
        val line = if (source.exhausted()) null else source.readUtf8LineStrict(8L * 1024 * 1024)
            .let { if (first) it.removePrefix("\uFEFF") else it }
        first = false
        if (line.isNullOrEmpty()) {
            if (hasData && !emit(Frame(event, data.toString(), seq))) return
            event = ""; seq = null; data.clear(); hasData = false
            if (line == null) return
            continue
        }
        if (line.startsWith(":")) continue
        val v = line.substringAfter(':', "").removePrefix(" ")
        when (line.substringBefore(':')) {
            "event" -> event = v.trim()
            "id" -> seq = v.trim().toLongOrNull()
            "data" -> {
                if (hasData) data.append('\n')
                data.append(v)
                if (data.length > 8 * 1024 * 1024) throw Problem("回复过长，已保留收到的内容")
                hasData = true
            }
        }
    }
}

internal class ReplayGap : Problem("流式记录已过期，正在获取完整结果")

object Wire {
    fun parse(frame: Frame, run: String = ""): List<Signal> {
        val data = frame.data
        if (data.trim() == "[DONE]") return if (run.isBlank()) listOf(Signal.Final(null)) else emptyList()
        val o = runCatching { JSONObject(data) }.getOrNull() ?: return when {
            frame.name == "message.delta" && !data.trimStart().startsWith("{") -> listOf(Signal.Text(data))
            frame.name == "error" -> listOf(Signal.Failure("服务器未能生成回复"))
            data.isBlank() || frame.name in listOf("ping", "heartbeat") -> emptyList()
            else -> throw Problem("收到无法识别的回复，已保留此前内容")
        }
        val name = o.str("event").ifBlank { frame.name.ifBlank { o.str("type") } }
        if (run.isNotBlank() && o.str("run_id").ifBlank { run } != run) throw Problem("任务标识不匹配")
        return buildList {
            when (name) {
                "replay.truncated" -> if (run.isNotBlank()) throw ReplayGap()
                "error", "run.failed", "run.cancelled", "run.canceled", "run.interrupted" -> {
                    val reason = when {
                        name.startsWith("run.cancel") -> "任务已停止"
                        name == "run.interrupted" -> "小主机中断了此次任务"
                        else -> "Hermes 未能完成任务"
                    }
                    add(Signal.Failure(reason, o.str("output")))
                    return@buildList
                }
                "run.completed" -> {
                    val output = o.str("output").ifBlank { o.str("final_response") }
                    if (o.optBoolean("partial") || o.optBoolean("interrupted") || !o.optBoolean("completed", true)
                        || o.optBoolean("failed") || (o.has("output") && output.isBlank())) {
                        add(Signal.Failure("任务未完整结束", output))
                    } else add(Signal.Final(output.ifBlank { null }, o.str("session_id")))
                    return@buildList
                }
                "message.interim", "assistant.commentary" -> if (!o.optBoolean("already_streamed")) {
                    add(Signal.Progress(o.str("text").take(240)))
                }
                "message.delta", "assistant.delta" -> {
                    val delta = o.str("delta").ifEmpty { o.str("text") }.ifEmpty { o.str("content") }
                    if (delta.isNotEmpty()) add(Signal.Text(delta))
                }
                "reasoning.available", "reasoning.delta" -> {
                    val note = o.str("text").ifEmpty { o.str("delta") }
                    if (note.isNotEmpty()) add(Signal.Note(note, name.endsWith("available")))
                }
                "approval.request", "approval_request", "clarify.request" -> {
                    val rid = o.str("run_id").ifBlank { run }
                    val legacy = name == "approval_request" && rid.isBlank()
                    val clarify = name == "clarify.request"
                    val values = o.strings("choices").ifEmpty { o.strings("options") }
                    val options = when {
                        clarify -> values.take(12)
                        legacy -> values.filter { it in setOf("/approve", "/approve session", "/deny", "/reject") }
                        else -> values.ifEmpty { listOf("once", "deny") }.filter { it in setOf("once", "session", "deny") }
                    }
                    if (!legacy) rid.checkedId()
                    if (options.isEmpty() && !clarify) throw Problem("该确认请求没有可用选项")
                    if (data.length > 20000) throw Problem("确认内容过长，请在小主机上核对")
                    add(Signal.Ask(ApprovalRequest(
                        id = o.str("request_id").ifBlank { o.str("id") },
                        title = o.str("title").ifBlank { if (clarify) "需要补充信息" else "需要你的确认" },
                        detail = listOf("description", "command", "detail", "question")
                            .map(o::str).filter { it.isNotBlank() }.distinct().joinToString("\n"),
                        options = options.distinct(), run = rid,
                        kind = if (legacy) "legacy" else if (clarify) "clarify" else "approval"
                    )))
                }
                "approval.responded", "clarify.responded" -> add(Signal.Answered)
                "hermes.tool.progress", "tool.started", "tool.completed", "tool.failed" -> {
                    val title = listOf("tool", "name", "title", "function").map(o::str)
                        .firstOrNull { it.isNotBlank() } ?: "调用工具"
                    val status = if (o.optBoolean("error") || o.optBoolean("is_error") || name == "tool.failed") "error"
                        else o.str("status").ifBlank { if (name == "tool.completed") "completed" else "started" }
                    add(Signal.Tool(ToolCall(o.str("id").ifBlank { o.str("tool_call_id") }.take(180),
                        "", title.take(180), status.take(48), o.str("preview").take(1700), false)))
                    return@buildList
                }
            }
            if (!o.isNull("error") && o.opt("error") != false) {
                add(Signal.Failure("Hermes 返回错误，请检查模型与服务状态"))
                return@buildList
            }
            val choice = o.optJSONArray("choices")?.optJSONObject(0) ?: return@buildList
            val d = choice.optJSONObject("delta") ?: choice.optJSONObject("message")
            if (d != null) {
                val note = d.str("reasoning_content").ifEmpty { d.str("reasoning") }.ifEmpty { d.str("thinking") }
                if (note.isNotEmpty()) add(Signal.Note(note))
                val content = when (val c = d.opt("content")) {
                    is String -> c
                    is JSONArray -> (0 until c.length()).joinToString("") { c.optJSONObject(it)?.str("text").orEmpty() }
                    else -> ""
                }
                if (content.isNotEmpty()) add(Signal.Text(content))
            }
            when (choice.str("finish_reason")) {
                "stop" -> add(Signal.Final(null))
                "length" -> add(Signal.Failure("已达到本次回复上限"))
                "error", "content_filter" -> add(Signal.Failure("回复未能完成"))
            }
        }
    }
}
