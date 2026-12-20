@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.hermes.chat.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.hermes.chat.Live
import com.hermes.chat.data.model.Attachment

@Composable
fun Composer(vm: HomeModel, focus: FocusRequester, expanded: Boolean, toggle: () -> Unit, live: Live?,
             modifier: Modifier, send: () -> Unit) {
    var files by remember { mutableStateOf(false) }
    var commands by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> vm.attach(uris) }
    val keyboard = LocalSoftwareKeyboardController.current
    val haptic = LocalHapticFeedback.current
    val manager = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    val draft = vm.draft
    val enabled = !vm.attaching && !vm.sending && !draft.empty
    val canSend = enabled && live == null
    val line by animateColorAsState(if (focused) P.gold.copy(.48f) else P.border, label = "输入焦点")
    val bg by animateColorAsState(if (live != null) P.raised else if (enabled) P.raised else P.field, label = "发送状态")
    var field by remember(vm.id) { mutableStateOf(TextFieldValue(draft.text, TextRange(draft.text.length))) }
    if (field.text != draft.text) field = TextFieldValue(draft.text, TextRange(draft.text.length))
    val shape = RoundedCornerShape(25.dp)
    Column(modifier.widthIn(max = MaxWidth).fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 5.dp, bottom = 10.dp)
        .shadow(13.dp, shape, ambientColor = Color(0x382E2216), spotColor = Color(0x282E2216))
        .background(P.panel, shape).border(1.dp, line, shape).padding(9.dp)) {
        if (expanded) Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("编辑消息", fontWeight = FontWeight.Medium, fontSize = 15.sp, modifier = Modifier.weight(1f))
            Text("${draft.text.length} 字", color = P.muted, fontSize = 12.sp, modifier = Modifier.padding(end = 10.dp))
        }
        if (draft.files.isNotEmpty()) {
            LazyRow(Modifier.fillMaxWidth().padding(6.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                items(draft.files, key = { it.path }) { a -> FileChip(a) { vm.removeFile(a) } }
            }
        }
        BasicTextField(
            value = field, onValueChange = { value ->
                if (!vm.sending && value.text.length <= 64000) {
                    field = value
                    if (value.text != vm.draft.text) vm.edit(value.text)
                } else if (value.text.length > 64000) vm.alert("一次最多输入 64000 个字符")
            }, readOnly = vm.sending,
            textStyle = TextStyle(fontSize = 16.sp, color = P.ink, lineHeight = 23.sp),
            cursorBrush = SolidColor(P.gold), maxLines = if (expanded) Int.MAX_VALUE else 5,
            modifier = Modifier.fillMaxWidth().then(if (expanded) Modifier.weight(1f) else Modifier.heightIn(min = 44.dp))
                .focusRequester(focus).onFocusChanged { focused = it.isFocused }
                .onPreviewKeyEvent {
                    if (it.key == Key.Enter && it.type == KeyEventType.KeyDown && it.isCtrlPressed && canSend) {
                        send(); true
                    } else false
                }.semantics { contentDescription = "消息输入框" },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 9.dp)) {
                    if (field.text.isEmpty()) Text(if (live == null) "给 Hermes 发消息" else "可以先写下一条…",
                        color = P.muted, fontSize = 16.sp, lineHeight = 23.sp)
                    inner()
                }
            })
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (vm.attaching) Box(Modifier.size(46.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            } else ActionIcon(Icons.Rounded.AddCircleOutline, "添加附件", tint = P.secondary, size = 24) {
                manager.clearFocus(); keyboard?.hide(); files = true
            }
            ActionIcon(Icons.Rounded.Terminal, "快捷指令", tint = P.secondary, size = 22) {
                manager.clearFocus(); keyboard?.hide(); commands = true
            }
            ActionIcon(if (expanded) Icons.Rounded.CloseFullscreen else Icons.Rounded.OpenInFull,
                if (expanded) "收起编辑器" else "展开编辑器", tint = P.secondary, size = 19) {
                toggle(); focus.requestFocus(); keyboard?.show()
            }
            Spacer(Modifier.weight(1f))
            if (live != null && !live.stopping) Text("停止", fontSize = 12.sp, color = P.secondary)
            Box(Modifier.size(48.dp).clip(CircleShape).clickable(enabled = canSend || (live != null && !live.stopping),
                role = Role.Button, onClickLabel = if (live == null) "发送" else "停止回复") {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                if (live != null) vm.engine.stop(vm.id) else send()
            }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(43.dp).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
                    val tint = if (live == null && !canSend) P.muted else if (P.night) P.paper else Color.White
                    if (live?.stopping == true || vm.sending) CircularProgressIndicator(Modifier.size(18.dp), color = tint, strokeWidth = 2.dp)
                    else Icon(if (live == null) Icons.Rounded.ArrowUpward else Icons.Rounded.Stop,
                        if (live == null) "发送" else "停止回复", Modifier.size(24.dp), tint = tint)
                }
            }
        }
    }
    if (files) ModalBottomSheet(onDismissRequest = { files = false }, containerColor = P.panel) {
        NavRow(Icons.Rounded.PhotoLibrary, "选择图片", "发送前压缩并移除原始照片元数据") {
            files = false
            picker.launch(arrayOf("image/*"))
        }
        NavRow(Icons.Rounded.Description, "选择文本文件", "TXT、Markdown、CSV、代码等 UTF-8 文件") {
            files = false
            picker.launch(arrayOf("*/*"))
        }
        Text("最多 6 个，处理后合计 6 MB。文字会随本次消息发送，图片需要支持视觉的模型。", Modifier.padding(19.dp),
            fontSize = 12.sp, lineHeight = 18.sp, color = P.secondary)
    }
    if (commands) ModalBottomSheet(onDismissRequest = { commands = false }, containerColor = P.panel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        var q by remember { mutableStateOf("") }
        Column(Modifier.padding(horizontal = 19.dp).fillMaxHeight(.72f).imePadding()) {
            Text("快捷指令", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text("点击填入输入框。可用指令取决于小主机版本。", color = P.secondary,
                modifier = Modifier.padding(vertical = 7.dp), fontSize = 13.sp)
            OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text("搜索指令") }, shape = RoundedCornerShape(16.dp))
            val results = SlashCommands.all.filter { it.command.contains(q, true) || it.description.contains(q, true) }
            LazyColumn {
                if (results.isEmpty()) item { Text("没有匹配的指令", Modifier.padding(vertical = 20.dp), color = P.muted) }
                items(results) { item ->
                    Row(Modifier.fillMaxWidth().clickable {
                        vm.edit(item.command + " " + vm.draft.text)
                        commands = false; focus.requestFocus(); keyboard?.show()
                    }.padding(vertical = 15.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(item.command, color = P.gold, fontWeight = FontWeight.SemiBold)
                        Text(item.description, Modifier.padding(start = 16.dp), color = P.secondary, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun FileChip(a: Attachment, thumbnail: Boolean = true, remove: (() -> Unit)? = null) {
    var preview by remember(a.path) { mutableStateOf(false) }
    val readable = a.path.isNotBlank() && a.mime.startsWith("text/")
    if (preview) TextPreview(a) { preview = false }
    Row(Modifier.clip(RoundedCornerShape(14.dp)).background(P.field)
        .then(if (readable) Modifier.clickable(onClickLabel = "阅读文本附件") { preview = true } else Modifier)
        .padding(start = 12.dp, end = if (remove == null) 12.dp else 0.dp)
        .heightIn(min = 45.dp), verticalAlignment = Alignment.CenterVertically) {
        if (thumbnail && a.mime.startsWith("image/")) Thumb(a)
        else Icon(Icons.Rounded.Description, null, Modifier.size(19.dp), tint = P.gold)
        Column(Modifier.padding(horizontal = 6.dp).widthIn(max = 155.dp)) {
            Text(a.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (a.size >= 1048576) "%.1f MB".format(a.size / 1048576.0) else "${(a.size / 1024).coerceAtLeast(1)} KB",
                fontSize = 11.sp, lineHeight = 14.sp, color = P.muted)
        }
        if (remove != null) ActionIcon(Icons.Rounded.Close, "移除附件", size = 18, onClick = remove)
    }
}
