@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.hermes.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hermes.chat.data.local.MessageEntity
import com.hermes.chat.data.model.ToolCall
import kotlinx.coroutines.launch

/** Keep the reply's measured height constant while inspecting its tool calls. */
@Composable
internal fun DetailEntry(count: Int, onOpen: () -> Unit) {
    Row(
        Modifier.padding(bottom = 10.dp).fillMaxWidth().clip(RoundedCornerShape(15.dp))
            .background(P.field).clickable(role = Role.Button, onClickLabel = "查看详情", onClick = onOpen)
            .heightIn(min = 48.dp).padding(horizontal = 13.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(if (count == 0) Icons.Rounded.Lightbulb else Icons.Rounded.AccountTree, null, Modifier.size(17.dp), tint = P.secondary)
        Text(if (count == 0) "思考过程" else "调用了 $count 次工具",
            Modifier.weight(1f).padding(horizontal = 9.dp), fontSize = 13.sp, color = P.secondary)
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(19.dp), tint = P.muted)
    }
}

/** A sibling of the transcript, so recycling the original lazy item cannot dismiss the sheet. */
@Composable
internal fun ReplyDetails(message: MessageEntity, dismiss: () -> Unit) {
    val tools = remember(message.toolCallsJson) { message.toolCalls() }
    val note = message.reasoning
    val tabs = tools.isNotEmpty() && note.isNotBlank()
    var showNote by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val scroll = rememberScrollState()
    // The list leaves composition on a tab switch. Keep disclosure state here, in
    // memory for this reply only. No preview or reasoning text enters saved state.
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = sheet, containerColor = P.panel,
        dragHandle = { BottomSheetDefaults.DragHandle(color = P.border) }) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val limit = maxHeight * .79f
            Column(Modifier.fillMaxWidth().heightIn(min = if (tabs) limit else 0.dp, max = limit)) {
                Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val title = "工具调用 · ${tools.size}"
                    if (tabs) {
                        Box(Modifier.weight(1f).padding(end = 6.dp)) {
                            Options(listOf(false, true), showNote, { if (it) "思考过程" else title }) { showNote = it }
                        }
                    } else {
                        Text(if (tools.isEmpty()) "思考过程" else title, Modifier.weight(1f),
                            fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
                    }
                    ActionIcon(Icons.Rounded.Close, "关闭详情", tint = P.secondary) {
                        scope.launch { sheet.hide(); if (!sheet.isVisible) dismiss() }
                    }
                }
                HorizontalDivider(color = P.border.copy(alpha = .65f))
                if (tools.isEmpty() || (tabs && showNote)) {
                    SelectionContainer(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(scroll)) {
                        Text(note, Modifier.padding(20.dp), color = P.ink, fontSize = 15.sp, lineHeight = 25.sp)
                    }
                } else {
                    LazyColumn(state = list, modifier = Modifier.fillMaxWidth().weight(1f, fill = false)
                        .testTag("tool-records"), contentPadding = PaddingValues(horizontal = 19.dp, vertical = 5.dp)) {
                        itemsIndexed(tools) { index, call ->
                            if (index > 0) HorizontalDivider(Modifier.padding(start = 40.dp), color = P.border.copy(alpha = .6f))
                            val record = if (call.id.isBlank()) "step-$index" else "id-${call.id}"
                            ToolRecord(index, call, message.isStreaming, expanded[record] == true) {
                                expanded[record] = expanded[record] != true
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolRecord(index: Int, tool: ToolCall, streaming: Boolean, expanded: Boolean, toggle: () -> Unit) {
    val (status, color) = when (tool.status.lowercase()) {
        "completed", "done", "success" -> "已完成" to P.green
        "error", "failed" -> "出错" to P.red
        "started", "running" -> if (streaming) "执行中" to P.gold else "已记录" to P.secondary
        else -> "已记录" to P.secondary
    }
    val action = if (expanded) "收起预览" else "展开预览"
    Row(Modifier.fillMaxWidth().padding(vertical = 15.dp)) {
        Box(Modifier.size(29.dp).clip(CircleShape).background(P.field), contentAlignment = Alignment.Center) {
            Text((index + 1).toString().padStart(2, '0'), fontSize = 12.sp, color = P.secondary, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.width(11.dp))
        BoxWithConstraints(Modifier.weight(1f)) {
            // Adding a button in onTextLayout makes a lazy row grow *after* the list
            // has aligned its last item. Measure at the real width on the first pass.
            val style = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace,
                fontSize = 13.sp, lineHeight = 20.sp)
            val width = constraints.maxWidth
            val measurer = rememberTextMeasurer(cacheSize = 0)
            val hasPreview = tool.preview.isNotBlank()
            val clipped = remember(tool.preview, width, style, measurer) {
                hasPreview && measurer.measure(tool.preview, style = style, maxLines = 3,
                    overflow = TextOverflow.Ellipsis, constraints = Constraints(maxWidth = width)).hasVisualOverflow
            }
            val canExpand = hasPreview && (clipped || expanded)
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().heightIn(min = 29.dp).then(
                    if (canExpand) Modifier.clickable(role = Role.Button, onClickLabel = action, onClick = toggle)
                    else Modifier
                ), verticalAlignment = Alignment.CenterVertically) {
                    Text(tool.title, Modifier.weight(1f).padding(end = 10.dp), color = P.ink,
                        fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
                    Box(Modifier.size(6.dp).clip(CircleShape).background(color))
                    Text(status, Modifier.padding(start = 5.dp), color = color, fontSize = 12.sp)
                }
                if (hasPreview) {
                    SelectionContainer {
                        Text(tool.preview, Modifier.padding(top = 4.dp), style = style, color = P.secondary,
                            maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (canExpand) {
                    Row(Modifier.clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = toggle)
                        .heightIn(min = 40.dp).padding(end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(action, color = P.gold, fontSize = 13.sp)
                        Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            null, Modifier.size(17.dp), tint = P.gold)
                    }
                }
            }
        }
    }
}
