package com.hermes.chat.ui

import android.app.Activity
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.view.WindowCompat
import com.hermes.chat.R

@Immutable
data class Palette(
    val night: Boolean, val paper: Color, val ink: Color, val secondary: Color,
    val muted: Color, val panel: Color, val field: Color, val border: Color, val tint: Color,
    val gold: Color, val green: Color, val red: Color, val raised: Color, val bubble: Color
)
private val Light = Palette(false,
    Color(0xFFFBFAF7), Color(0xFF25231F), Color(0xFF635F57), Color(0xFF817C73),
    Color.White, Color(0xFFF2F0EA), Color(0xFFE6E2DA), Color(0xFFFFEEDB),
    Color(0xFFAC4B0D), Color(0xFF177858), Color(0xFFB6342B), Color(0xFF272623), Color(0xFFF0EDE6))
private val Dark = Palette(true,
    Color(0xFF161615), Color(0xFFF4F1EA), Color(0xFFC0BBB2), Color(0xFFA29E95),
    Color(0xFF232321), Color(0xFF2B2A28), Color(0xFF383732), Color(0xFF412C1D),
    Color(0xFFFFB364), Color(0xFF6CDBB5), Color(0xFFFF948E), Color(0xFFF9B467), Color(0xFF302F2B))
private val LocalInk = staticCompositionLocalOf { Light }
val P: Palette @Composable get() = LocalInk.current
val MaxWidth = 720.dp

@Composable
fun HermesTheme(mode: String, content: @Composable () -> Unit) {
    val dark = when (mode) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
    val p = if (dark) Dark else Light
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window
        if (window != null) WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    val colors = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.gold, onPrimary = if (dark) p.paper else Color.White,
        primaryContainer = p.tint, onPrimaryContainer = p.gold, secondaryContainer = p.field,
        onSecondaryContainer = p.ink, onSurface = p.ink, onBackground = p.ink, background = p.paper,
        surface = p.paper, surfaceVariant = p.field, surfaceContainer = p.panel, surfaceContainerHigh = p.panel,
        surfaceContainerHighest = p.field, surfaceTint = Color.Transparent, onSurfaceVariant = p.secondary,
        error = p.red, outline = p.muted, outlineVariant = p.border, inverseSurface = p.ink, inverseOnSurface = p.paper
    )
    CompositionLocalProvider(LocalInk provides p) {
        MaterialTheme(colorScheme = colors) { CompositionLocalProvider(LocalContentColor provides p.ink) { ProvideTextStyle(MaterialTheme.typography.bodyMedium) { content() } } }
    }
}

@Composable
fun ActionIcon(icon: ImageVector, name: String, modifier: Modifier = Modifier,
               tint: Color = P.ink, size: Int = 23, enabled: Boolean = true, onClick: () -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    val down by interactions.collectIsPressedAsState()
    val scale by androidx.compose.animation.core.animateFloatAsState(if (down) .89f else 1f, label = "按压")
    IconButton(enabled = enabled, onClick = onClick, modifier = modifier.scale(scale), interactionSource = interactions) {
        Icon(icon, name, tint = if (enabled) tint else tint.copy(alpha = .35f), modifier = Modifier.size(size.dp))
    }
}

@Composable
fun Primary(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null,
            enabled: Boolean = true, working: Boolean = false, onClick: () -> Unit) {
    Button(onClick, modifier.heightIn(min = 50.dp), enabled = enabled && !working,
        shape = RoundedCornerShape(18.dp),
        colors = ButtonDefaults.buttonColors(containerColor = P.raised, contentColor = if (P.night) P.paper else Color.White)) {
        if (working) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = P.secondary)
        else if (icon != null) Icon(icon, null, Modifier.size(19.dp))
        if (icon != null || working) Spacer(Modifier.width(8.dp))
        Text(text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

@Composable
fun Wing(size: Dp = 30.dp, tile: Boolean = true) {
    Box(Modifier.size(size).then(if (tile) Modifier.clip(RoundedCornerShape(30))
        .background(Brush.verticalGradient(listOf(Color(0xFF37332F), Color(0xFF1C1B19)))) else Modifier),
        contentAlignment = Alignment.Center) {
        Image(painterResource(R.drawable.ic_wing), null, Modifier.fillMaxSize().scale(if (tile) 1.12f else 1.6f))
    }
}

/** A small orbital illustration drawn at device density, never loaded from a server. */
@Composable
fun Emblem(modifier: Modifier = Modifier) {
    val p = P
    Box(modifier.size(222.dp, 138.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val r = size.height / 2
            drawCircle(Brush.radialGradient(listOf(Color(0xFFF8B154).copy(alpha = if (p.night) .18f else .25f),
                Color.Transparent), center, r * 1.45f), r * 1.45f)
            rotate(-19f) {
                listOf(.72f, 1.06f, 1.45f).forEachIndexed { i, v ->
                    val half = Offset(r * v, r * v * .48f)
                    drawOval(p.gold.copy(alpha = .25f - .045f * i), center - half,
                        Size(2f * half.x, 2f * half.y), style = Stroke(.75.dp.toPx()))
                }
            }
            fun star(x: Float, y: Float, rad: Float) {
                val c = Offset(center.x + x*r, center.y + y*r)
                val a = rad*r
                drawPath(Path().apply {
                    moveTo(c.x, c.y-a)
                    quadraticTo(c.x+a*.08f,c.y-a*.08f, c.x+a,c.y)
                    quadraticTo(c.x+a*.08f,c.y+a*.08f, c.x,c.y+a)
                    quadraticTo(c.x-a*.08f,c.y+a*.08f, c.x-a,c.y)
                    quadraticTo(c.x-a*.08f,c.y-a*.08f, c.x,c.y-a)
                }, Color(0xFFF19733))
            }
            star(.81f,-.58f,.14f)
            star(-.94f,.36f,.09f)
            drawCircle(p.gold.copy(.64f), 2.dp.toPx(), center + Offset(-r*.85f,-r*.37f))
            drawCircle(p.gold.copy(.48f), 1.8.dp.toPx(), center + Offset(r*1.1f,r*.17f))
        }
        Box(Modifier.shadow(14.dp, RoundedCornerShape(22.dp), ambientColor = Color(0xFFBB7026), spotColor = Color(0xFF824517))) {
            Wing(70.dp)
        }
    }
}

@Composable
fun PageTop(title: String, back: () -> Unit, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        ActionIcon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", onClick = back)
        Text(title, Modifier.weight(1f).padding(horizontal = 8.dp), fontSize = 20.sp, color = P.ink,
            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing()
    }
}

@Composable
fun Caption(label: String) {
    Text(label, Modifier.padding(start = 6.dp, top = 20.dp, bottom = 9.dp), fontSize = 13.sp,
        fontWeight = FontWeight.Medium, color = P.secondary)
}

@Composable
fun Group(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(P.panel)
        .border(1.dp, P.border.copy(.7f), RoundedCornerShape(20.dp))) { content() }
}

@Composable
fun NavRow(icon: ImageVector, title: String, sub: String = "", tint: Color = P.ink,
           tail: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 17.dp, vertical = 13.dp)
        .heightIn(min = 30.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(21.dp), tint = tint)
        Column(Modifier.padding(horizontal = 14.dp).weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = tint)
            if (sub.isNotEmpty()) Text(sub, fontSize = 12.sp, lineHeight = 18.sp, color = P.secondary)
        }
        if (tail != null) tail() else Icon(Icons.Rounded.ChevronRight, null, Modifier.size(20.dp), tint = P.muted)
    }
}

@Composable
fun <T> Options(choices: List<T>, chosen: T, name: (T) -> String, onChoose: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(P.field).padding(4.dp)) {
        choices.forEach { value ->
            val active = chosen == value
            val bg by animateColorAsState(if (active) P.panel else Color.Transparent, label = "切换")
            Box(Modifier.weight(1f).heightIn(min = 42.dp).clip(RoundedCornerShape(12.dp))
                .background(bg).clickable { onChoose(value) }.semantics { selected = active },
                contentAlignment = Alignment.Center) {
                Text(name(value), fontSize = 14.sp, color = if (active) P.ink else P.secondary,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

@Composable
fun Confirm(title: String, text: String, action: String, danger: Boolean = false, close: () -> Unit, yes: () -> Unit) {
    AlertDialog(onDismissRequest = close, containerColor = P.panel,
        title = { Text(title, fontSize = 19.sp, fontWeight = FontWeight.SemiBold) },
        text = { Text(text, color = P.secondary, modifier = Modifier.verticalScroll(rememberScrollState())) },
        dismissButton = { TextButton(onClick = close) { Text("取消", color = P.secondary) } },
        confirmButton = { TextButton(onClick = { close(); yes() }) {
            Text(action, color = if (danger) P.red else P.gold, fontWeight = FontWeight.Bold)
        } })
}
