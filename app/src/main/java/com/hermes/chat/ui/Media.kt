package com.hermes.chat.ui

import android.graphics.ImageDecoder
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.unit.sp
import com.hermes.chat.data.remote.readable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import com.hermes.chat.data.model.Attachment
import kotlinx.coroutines.*
import java.io.File

@Composable
private fun imageOf(a: Attachment, edge: Int): ImageBitmap? {
    val context = LocalContext.current.applicationContext
    val value by produceState<ImageBitmap?>(null, a.path, edge) {
        value = withContext(Dispatchers.IO) {
            if (!a.owned(context)) return@withContext null
            runCatching {
                val source = ImageDecoder.createSource(File(a.path))
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val w = info.size.width
                    val h = info.size.height
                    val ratio = (edge.toFloat() / maxOf(w,h)).coerceAtMost(1f)
                    decoder.setTargetSize((w * ratio).toInt().coerceAtLeast(1), (h * ratio).toInt().coerceAtLeast(1))
                }.asImageBitmap()
            }.getOrNull()
        }
    }
    return value
}

@Composable
fun TextPreview(a: Attachment, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val content by produceState<String?>(null, a.path) {
        value = withContext(Dispatchers.IO) {
            if (!a.owned(context)) "找不到本机附件"
            else runCatching { a.readText() }.getOrElse { it.readable() }
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false,
        securePolicy = SecureFlagPolicy.Inherit)) {
        Column(Modifier.fillMaxSize().background(P.paper).safeDrawingPadding()) {
            PageTop(a.name, close)
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(19.dp)) {
                SelectionContainer {
                    Text(content ?: "读取中…", fontSize = 15.sp, lineHeight = 24.sp, color = P.ink)
                }
            }
        }
    }
}

@Composable
fun Thumb(a: Attachment, large: Boolean = false) {
    var expand by remember(a.path) { mutableStateOf(false) }
    val image = imageOf(a, if (large) 720 else 146)
    if (image == null) {
        if (large) FileChip(a, thumbnail = false)
        else Icon(Icons.Rounded.Image, null, Modifier.size(23.dp), tint = P.gold)
        return
    }
    val thumbSize = if (large) Modifier.sizeIn(maxWidth = 210.dp, maxHeight = 210.dp)
        .aspectRatio((image.width.toFloat() / image.height).coerceIn(.68f, 1.8f))
        else Modifier.size(35.dp)
    Image(image, a.name, thumbSize.clip(RoundedCornerShape(if (large) 17.dp else 9.dp)).clickable { expand = true },
        contentScale = ContentScale.Crop)
    if (expand) {
        Dialog(onDismissRequest = { expand = false }, properties = DialogProperties(usePlatformDefaultWidth = false,
            securePolicy = SecureFlagPolicy.Inherit, decorFitsSystemWindows = false)) {
            val highRes = imageOf(a, 2200)
            var scale by remember { mutableFloatStateOf(1f) }
            var offset by remember { mutableStateOf(Offset.Zero) }
            val transform = rememberTransformableState { zoom, pan, _ ->
                scale = (scale * zoom).coerceIn(1f, 6f)
                offset = if (scale <= 1f) Offset.Zero else offset + pan
            }
            Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
                Image(highRes ?: image, a.name, Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale; scaleY = scale
                    val boundX = size.width * (scale - 1f) / 2f
                    val boundY = size.height * (scale - 1f) / 2f
                    translationX = offset.x.coerceIn(-boundX,boundX)
                    translationY = offset.y.coerceIn(-boundY,boundY)
                }.transformable(transform).pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { scale = if (scale > 1f) 1f else 2.5f; offset = Offset.Zero })
                }, contentScale = ContentScale.Fit)
                Row(Modifier.fillMaxWidth().background(Color.Black.copy(.6f)).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ActionIcon(Icons.Rounded.Close, "关闭图片", tint = Color.White) { expand = false }
                    Text(a.name, Modifier.padding(horizontal = 8.dp), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
