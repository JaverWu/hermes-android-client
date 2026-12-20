@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.hermes.chat.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.os.Build
import android.os.PersistableBundle
import android.util.TypedValue
import android.widget.TextView
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import com.hermes.chat.Live
import com.hermes.chat.data.local.MessageEntity
import com.hermes.chat.data.model.*
import io.noties.markwon.*
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import kotlinx.coroutines.*

@Composable
fun Message(vm: HomeModel, m: MessageEntity, live: Live?, last: Boolean, hide: () -> Unit, focusInput: () -> Unit, reading: Boolean = false) {
    val mine = m.role == "user"
    var retry by remember { mutableStateOf(false) }
    var actions by remember { mutableStateOf(false) }
    fun addToDraft(text: String) {
        vm.edit(vm.draft.text.let { if (it.isBlank()) text else it + "\n" + text })
        focusInput()
    }
    val context = LocalContext.current
    val font = vm.appearance.font
    val time = remember(m.createdAt) { m.createdAt.time().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")) }
    val attachments = remember(m.attachmentsJson) { m.attachments() }
    val pending = remember(m.requestJson) { ApprovalRequest.stored(m.requestJson) }
    val tools = remember(m.toolCallsJson) { m.toolCalls() }
    when {
        mine -> {
            Column(Modifier.fillMaxWidth().padding(start = 29.dp, top = 6.dp, bottom = 13.dp),
                horizontalAlignment = Alignment.End) {
                attachments.forEach {
                    if (it.mime.startsWith("image/")) Thumb(it, true) else FileChip(it)
                    Spacer(Modifier.height(5.dp))
                }
                if (m.content.isNotBlank()) {
                    Box(Modifier.clip(RoundedCornerShape(21.dp, 21.dp, 5.dp, 21.dp))
                        .background(P.bubble).padding(horizontal = 16.dp, vertical = 11.dp)) {
                        SelectionContainer { Text(m.content, fontSize = font.sp, color = P.ink, lineHeight = (font * 1.52).sp) }
                    }
                }
                Row(Modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled = m.content.isNotBlank()) {
                    hide(); actions = true
                }.padding(horizontal = 3.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (m.content.isNotBlank()) Icon(Icons.Rounded.MoreHoriz, "消息操作", Modifier.size(17.dp), tint = P.muted)
                    Text(time, fontSize = 11.sp, lineHeight = 16.sp, color = P.muted, modifier = Modifier.padding(start = 6.dp))
                }
            }
        }
        m.role == "assistant" -> {
            Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp)) {
                Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    HermesMark(26.dp)
                    Text("Hermes", Modifier.padding(start = 9.dp, end = 8.dp), fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp, color = P.ink)
                    if (reading) Text("已暂停跟随", fontSize = 11.sp, color = P.muted)
                    else if (m.isStreaming) {
                        Dots()
                        Text(live?.label ?: "正在接收", Modifier.weight(1f).padding(start = 6.dp),
                            fontSize = 12.sp, color = P.gold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else Text(time, fontSize = 11.sp, color = P.muted)
                }
                if (tools.isNotEmpty() || m.reasoning.isNotBlank()) Details(tools, m.reasoning)
                if (m.content.isNotBlank()) {
                    when {
                        m.content.length > 180000 || (m.isStreaming && m.content.length > 24000) ->
                            SelectionContainer { Text(m.content, fontSize = font.sp, lineHeight = (font * 1.62).sp, color = P.ink) }
                        m.isStreaming -> Markdown(m.content, font)
                        else -> RichReply(m.content, font, vm)
                    }
                }
                if (pending != null && (m.isStreaming || (last && live == null && pending.kind == "legacy"))) {
                    ApprovalBox(pending) { vm.answer(m, it) }
                }
                if (m.failure.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(14.dp))
                        .background(P.tint).padding(start = 13.dp, end = 4.dp).heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Info, null, Modifier.size(17.dp), tint = P.gold)
                        Text(m.failure, Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 10.dp), color = P.gold,
                            fontSize = 13.sp, lineHeight = 19.sp)
                        if (m.resumable && m.runId.isNotEmpty()) {
                            TextButton({ vm.resume(m) }) { Text("获取结果") }
                        } else if (last) {
                            TextButton({ retry = true }) { Text("重试") }
                        }
                    }
                }
                if (m.content.isNotBlank() && !m.isStreaming) {
                    Row(Modifier.offset(x = (-9).dp).padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        ActionIcon(Icons.Rounded.ContentCopy, "复制回复", Modifier.size(43.dp), tint = P.muted, size = 17) {
                            copy(context, m.content)
                            if (Build.VERSION.SDK_INT < 33) vm.alert("已复制")
                        }
                        ActionIcon(Icons.Rounded.FormatQuote, "引用回复", Modifier.size(43.dp), tint = P.muted, size = 20) {
                            addToDraft(m.content.take(1200).lineSequence().joinToString("\n") { "> $it" } +
                                (if (m.content.length > 1200) "…" else "") + "\n\n")
                        }
                        if (last && m.failure.isEmpty()) {
                            ActionIcon(Icons.Rounded.Refresh, "重新生成", Modifier.size(43.dp), tint = P.muted, size = 19) {
                                hide(); retry = true
                            }
                        }
                    }
                }
            }
        }
        else -> {
            val text = if (m.role == "approval") listOf(m.approvalTitle, m.approvalDetail, "来自旧版 · 仅供查看")
                .filter { it.isNotBlank() }.joinToString("\n") else m.content
            if (text.isNotBlank()) Text(text, Modifier.padding(12.dp), color = P.secondary, fontSize = 13.sp)
        }
    }
    if (actions) ModalBottomSheet(onDismissRequest = { actions = false }, containerColor = P.panel) {
        NavRow(Icons.Rounded.ContentCopy, "复制消息", tail = {}) {
            actions = false; copy(context, m.content)
            if (Build.VERSION.SDK_INT < 33) vm.alert("已复制")
        }
        NavRow(Icons.Rounded.Edit, "重新编辑", "将文字填入输入框，保留原消息", tail = {}) {
            actions = false
            addToDraft(m.content)
        }
        Spacer(Modifier.height(12.dp))
    }
    if (retry) Confirm("重新发送上一条消息？", "Hermes 将重新处理这条消息。如果之前已执行过操作，可能会重复执行。原回复会保留。",
        "重新发送", close = { retry = false }) { vm.retry(m) }
}

private fun copy(context: Context, text: String) {
    val clip = ClipData.newPlainText("Hermes", text)
    if (Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply {
        putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
    }
    runCatching { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip) }
}

@Composable
internal fun Dots() {
    val clock = rememberInfiniteTransition(label = "回复中")
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        repeat(3) { i ->
            val alpha by clock.animateFloat(.28f, 1f,
                infiniteRepeatable(tween(400), RepeatMode.Reverse, StartOffset(i * 130)), label = "进度")
            Box(Modifier.size(4.dp).alpha(alpha).clip(CircleShape).background(P.gold))
        }
    }
}

@Composable
private fun Details(tools: List<ToolCall>, note: String) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.padding(bottom = 10.dp).fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(P.field)) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 13.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.AccountTree, null, Modifier.size(16.dp), tint = P.secondary)
            Text(if (tools.isEmpty()) "思考过程" else "调用了 ${tools.size} 次工具",
                Modifier.weight(1f).padding(horizontal = 8.dp), fontSize = 13.sp, color = P.secondary)
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.size(18.dp), tint = P.secondary)
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(start = 13.dp, end = 13.dp, bottom = 12.dp)) {
                tools.forEach { t ->
                    Text(t.title, color = if (t.status == "error") P.red else P.ink,
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
                    if (t.preview.isNotBlank()) SelectionContainer {
                        Text(t.preview, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp, color = P.secondary)
                    }
                }
                if (note.isNotEmpty()) SelectionContainer {
                    Text(note, fontSize = 13.sp, lineHeight = 21.sp, color = P.secondary)
                }
            }
        }
    }
}

internal fun optionLabel(v: String): String = when (v) {
    "once", "/approve" -> "仅允许一次"
    "session", "/approve session" -> "本次会话允许"
    "deny", "/deny", "/reject" -> "拒绝"
    else -> v
}

@Composable
private fun ApprovalBox(ask: ApprovalRequest, choose: (String) -> Unit) {
    var confirm by remember(ask) { mutableStateOf("") }
    var answer by remember(ask) { mutableStateOf("") }
    val clarify = ask.kind == "clarify"
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp).clip(RoundedCornerShape(18.dp))
        .background(P.tint).padding(16.dp)) {
        Text(ask.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        if (ask.detail.isNotBlank()) SelectionContainer {
            Text(ask.detail, modifier = Modifier.padding(vertical = 10.dp), fontSize = 13.sp, fontFamily = FontFamily.Monospace)
        }
        ask.options.forEach { v ->
            val deny = v in listOf("deny", "/deny", "/reject")
            OutlinedButton({ if (deny || clarify) choose(v) else confirm = v }, Modifier.fillMaxWidth(),
                enabled = deny || clarify || ask.detail.isNotBlank(), shape = RoundedCornerShape(13.dp)) {
                Text(if (clarify) v else optionLabel(v), color = if (deny) P.red else P.gold)
            }
        }
        if (clarify) {
            OutlinedTextField(answer, { answer = it }, label = { Text("补充说明") }, modifier = Modifier.fillMaxWidth())
            TextButton({ choose(answer) }, enabled = answer.isNotBlank()) { Text("提交") }
        }
    }
    if (confirm.isNotBlank()) {
        val choice = confirm
        Confirm("允许 Hermes 执行？", ask.detail, optionLabel(choice),
            close = { confirm = "" }, yes = { choose(choice) })
    }
}

@Composable
private fun RichReply(text: String, font: Int, vm: HomeModel) {
    val context = LocalContext.current
    val sections = remember(text) { replySections(text) }
    sections.forEachIndexed { index, section ->
        if (index > 0) Spacer(Modifier.height(12.dp))
        if (section.language == null) Markdown(section.text, font)
        else Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(P.field)) {
            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(section.language.ifBlank { "代码" }, Modifier.weight(1f), fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp, color = P.secondary)
                TextButton({
                    copy(context, section.text)
                    if (Build.VERSION.SDK_INT < 33) vm.alert("已复制代码")
                }) {
                    Icon(Icons.Rounded.ContentCopy, null, Modifier.size(15.dp))
                    Text("复制代码", Modifier.padding(start = 5.dp), fontSize = 12.sp)
                }
            }
            HorizontalDivider(color = P.border)
            SelectionContainer {
                Text(section.text, Modifier.horizontalScroll(rememberScrollState()).padding(14.dp), softWrap = false,
                    fontFamily = FontFamily.Monospace, fontSize = (font - 2).sp, lineHeight = (font * 1.45).sp, color = P.ink)
            }
        }
    }
}

@Composable
internal fun Markdown(text: String, font: Int) {
    val p = P
    val context = LocalContext.current
    var url by remember { mutableStateOf("") }
    val renderer = remember(context, p) {
        Markwon.builder(context).usePlugin(StrikethroughPlugin.create()).usePlugin(TablePlugin.create(context))
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
                    builder.linkResolver { _, link ->
                        val u = link.toUri()
                        if (u.scheme in setOf("https", "http") && !u.host.isNullOrBlank()) url = link
                    }
                }
                override fun configureTheme(builder: MarkwonTheme.Builder) {
                    builder.linkColor(p.gold.toArgb()).codeBackgroundColor(p.field.toArgb())
                        .codeBlockBackgroundColor(p.field.toArgb()).codeTextColor(p.ink.toArgb())
                        .codeBlockTextColor(p.ink.toArgb()).headingBreakHeight(0)
                        .headingTextSizeMultipliers(floatArrayOf(1.28f, 1.19f, 1.13f, 1.08f, 1.04f, 1f))
                        .blockQuoteColor(p.gold.copy(.5f).toArgb())
                }
            }).build()
    }
    val rendered by produceState<android.text.Spanned?>(null, text, renderer) {
        value = withContext(Dispatchers.Default) { runCatching { renderer.toMarkdown(text) }.getOrNull() }
    }
    AndroidView(modifier = Modifier.fillMaxWidth(), factory = { ctx ->
        TextView(ctx).apply {
            includeFontPadding = false
            setLineSpacing(0f, 1.30f)
            setTextIsSelectable(true)
        }
    }, update = { view ->
        view.setTextColor(p.ink.toArgb())
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, font.toFloat())
        view.highlightColor = p.gold.copy(.22f).toArgb()
        val current = rendered
        if (current != null) renderer.setParsedMarkdown(view, current) else view.text = text
    })
    if (url.isNotBlank()) {
        val link = url
        Confirm("在浏览器中打开链接？", link, "打开", close = { url = "" }) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, link.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)) }
        }
    }
}
