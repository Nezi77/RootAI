package com.rootai

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ───────── Палитра ─────────
val BgBrush = Brush.verticalGradient(listOf(Color(0xFF0B1226), Color(0xFF05070D)))
val AccentBrush = Brush.horizontalGradient(listOf(Color(0xFF6C8CFF), Color(0xFFA06CFF)))
val Accent = Color(0xFF7C9BFF)
val Ok = Color(0xFF34D399)
val Warn = Color(0xFFFBBF24)
val Bad = Color(0xFFF87171)
val Ink = Color(0xFF0B1020)
val Dim = Color(0xB3FFFFFF)
val GlassFill = Color(0x14FFFFFF)
val GlassEdge = Color(0x26FFFFFF)
val Mono = FontFamily.Monospace

/** «Стекло»: полупрозрачная заливка + контур 1dp. Рисуется без clip/слоёв/теней — минимальная нагрузка на GPU. */
fun Modifier.glass(r: Dp = 16.dp, fill: Color = GlassFill): Modifier = this.drawBehind {
    val cr = CornerRadius(r.toPx())
    drawRoundRect(fill, cornerRadius = cr)
    drawRoundRect(GlassEdge, cornerRadius = cr, style = Stroke(width = 1.dp.toPx()))
}

object Perf {
    private fun weak(ctx: Context): Boolean {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return am.isLowRamDevice || am.memoryClass <= 192 || Runtime.getRuntime().availableProcessors() <= 4 || Build.VERSION.SDK_INT < 31
    }
    /** Lite: без blur, только полупрозрачность и короткие переходы. */
    fun lite(ctx: Context): Boolean = when (Store.liteMode) { 1 -> true; 2 -> false; else -> weak(ctx) }
    fun blurAllowed(ctx: Context): Boolean = Build.VERSION.SDK_INT >= 31 && !lite(ctx)
}

// ───────── Иконки (векторные пути Material, рисуются на Canvas) ─────────
object P {
    const val Chat = "M20 2H4c-1.1 0-2 .9-2 2v18l4-4h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2z"
    const val Chip = "M15 9H9v6h6V9zm-2 4h-2v-2h2v2zm8-2V9h-2V7c0-1.1-.9-2-2-2h-2V3h-2v2h-2V3H9v2H7c-1.1 0-2 .9-2 2v2H3v2h2v2H3v2h2v2c0 1.1.9 2 2 2h2v2h2v-2h2v2h2v-2h2c1.1 0 2-.9 2-2v-2h2v-2h-2v-2h2zm-4 6H7V7h10v10z"
    const val Ext = "M20.5 11H19V7c0-1.1-.9-2-2-2h-4V3.5C13 2.12 11.88 1 10.5 1S8 2.12 8 3.5V5H4c-1.1 0-1.99.9-1.99 2v3.8H3.5c1.49 0 2.7 1.21 2.7 2.7s-1.21 2.7-2.7 2.7H2V20c0 1.1.9 2 2 2h3.8v-1.5c0-1.49 1.21-2.7 2.7-2.7 1.49 0 2.7 1.21 2.7 2.7V22H17c1.1 0 2-.9 2-2v-4h1.5c1.38 0 2.5-1.12 2.5-2.5S21.88 11 20.5 11z"
    const val Spark = "M19 9l1.25-2.75L23 5l-2.75-1.25L19 1l-1.25 2.75L15 5l2.75 1.25L19 9zm-7.5.5L9 4 6.5 9.5 1 12l5.5 2.5L9 20l2.5-5.5L17 12l-5.5-2.5zM19 15l-1.25 2.75L15 19l2.75 1.25L19 23l1.25-2.75L23 19l-2.75-1.25L19 15z"
    const val Folder = "M10 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z"
    const val Gear = "M19.14 12.94c.04-.3.06-.61.06-.94 0-.32-.02-.64-.07-.94l2.03-1.58c.18-.14.23-.41.12-.61l-1.92-3.32c-.12-.22-.37-.29-.59-.22l-2.39.96c-.5-.38-1.03-.7-1.62-.94l-.36-2.54c-.04-.24-.24-.41-.48-.41h-3.84c-.24 0-.43.17-.47.41l-.36 2.54c-.59.24-1.13.57-1.62.94l-2.39-.96c-.22-.08-.47 0-.59.22L2.74 8.87c-.12.21-.08.47.12.61l2.03 1.58c-.05.3-.09.63-.09.94s.02.64.07.94l-2.03 1.58c-.18.14-.23.41-.12.61l1.92 3.32c.12.22.37.29.59.22l2.39-.96c.5.38 1.03.7 1.62.94l.36 2.54c.05.24.24.41.48.41h3.84c.24 0 .44-.17.47-.41l.36-2.54c.59-.24 1.13-.56 1.62-.94l2.39.96c.22.08.47 0 .59-.22l1.92-3.32c.12-.22.07-.47-.12-.61l-2.01-1.58zM12 15.6c-1.98 0-3.6-1.62-3.6-3.6s1.62-3.6 3.6-3.6 3.6 1.62 3.6 3.6-1.62 3.6-3.6 3.6z"
    const val Eye = "M12 4.5C7 4.5 2.73 7.61 1 12c1.73 4.39 6 7.5 11 7.5s9.27-3.11 11-7.5c-1.73-4.39-6-7.5-11-7.5zM12 17c-2.76 0-5-2.24-5-5s2.24-5 5-5 5 2.24 5 5-2.24 5-5 5zm0-8c-1.66 0-3 1.34-3 3s1.34 3 3 3 3-1.34 3-3-1.34-3-3-3z"
    const val Mic = "M12 14c1.66 0 3-1.34 3-3V5c0-1.66-1.34-3-3-3S9 3.34 9 5v6c0 1.66 1.34 3 3 3zm5.3-3c0 3-2.54 5.1-5.3 5.1S6.7 14 6.7 11H5c0 3.41 2.72 6.23 6 6.72V21h2v-3.28c3.28-.48 6-3.3 6-6.72h-1.7z"
    const val Send = "M2.01 21L23 12 2.01 3 2 10l15 2-15 2z"
    const val Delete = "M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z"
    const val Refresh = "M17.65 6.35C16.2 4.9 14.21 4 12 4c-4.42 0-7.99 3.58-7.99 8s3.57 8 7.99 8c3.73 0 6.84-2.55 7.73-6h-2.08c-.82 2.33-3.04 4-5.65 4-3.31 0-6-2.69-6-6s2.69-6 6-6c1.66 0 3.14.69 4.22 1.78L13 11h7V4l-2.35 2.35z"
    const val Add = "M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z"
    const val Up = "M4 12l1.41 1.41L11 7.83V20h2V7.83l5.58 5.59L20 12l-8-8-8 8z"
    const val Lock = "M18 8h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zm-6 9c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2zm3.1-9H8.9V6c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2z"
    const val Undo = "M12.5 8c-2.65 0-5.05.99-6.9 2.6L2 7v9h9l-3.62-3.62c1.39-1.16 3.16-1.88 5.12-1.88 3.54 0 6.55 2.31 7.6 5.5l2.37-.78C21.08 11.03 17.15 8 12.5 8z"
    const val Download = "M19 9h-4V3H9v6H5l7 7 7-7zM5 18v2h14v-2H5z"
    const val Check = "M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z"
    const val Warning = "M1 21h22L12 2 1 21zm12-3h-2v-2h2v2zm0-4h-2v-4h2v4z"
    const val Code = "M9.4 16.6L4.8 12l4.6-4.6L8 6l-6 6 6 6 1.4-1.4zm5.2 0l4.6-4.6-4.6-4.6L16 6l6 6-6 6-1.4-1.4z"
}

@Composable
fun Ic(d: String, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current, sz: Dp = 22.dp) {
    val path = remember(d) { PathParser().parsePathString(d).toPath() }
    Canvas(modifier.size(sz)) {
        val k = this.size.width / 24f
        scale(k, k, pivot = Offset.Zero) { drawPath(path, tint) }
    }
}

// ───────── Компоненты ─────────
@Composable
fun GradBtn(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: String? = null) {
    Row(
        modifier.height(46.dp).clip(RoundedCornerShape(23.dp))
            .background(if (enabled) AccentBrush else SolidColor(Color(0x22FFFFFF)))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) { Ic(icon, tint = if (enabled) Ink else Dim, sz = 18.dp); Spacer(Modifier.width(8.dp)) }
        Text(text, color = if (enabled) Ink else Dim, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1)
    }
}

@Composable
fun GhostBtn(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: String? = null, tint: Color = Color.White) {
    Row(
        modifier.height(40.dp).clip(RoundedCornerShape(20.dp)).clickable(onClick = onClick).glass(20.dp).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center
    ) {
        if (icon != null) { Ic(icon, tint = tint, sz = 18.dp); Spacer(Modifier.width(6.dp)) }
        Text(text, color = tint, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
fun IconBtn(d: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = Color.White) {
    Box(modifier.size(40.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) { Ic(d, tint = tint) }
}

@Composable
fun Tag(text: String, color: Color) {
    Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(color.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 3.dp))
}

@Composable
fun Seg(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.glass(20.dp).padding(3.dp)) {
        options.forEachIndexed { i, t ->
            val sel = i == selected
            Text(t, color = if (sel) Ink else Dim, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.clip(RoundedCornerShape(17.dp)).then(if (sel) Modifier.background(AccentBrush) else Modifier)
                    .clickable { onSelect(i) }.padding(horizontal = 14.dp, vertical = 6.dp))
        }
    }
}

/** Лёгкий переключатель без анимаций. */
@Composable
fun Toggle(checked: Boolean, onChange: (Boolean) -> Unit) {
    Box(
        Modifier.size(46.dp, 26.dp).clip(CircleShape).background(if (checked) Accent else Color(0x33FFFFFF))
            .clickable { onChange(!checked) }.padding(3.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart
    ) { Box(Modifier.size(20.dp).clip(CircleShape).background(Color.White)) }
}

@Composable
fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Accent, unfocusedBorderColor = GlassEdge,
    focusedContainerColor = GlassFill, unfocusedContainerColor = GlassFill,
    cursorColor = Accent, focusedTextColor = Color.White, unfocusedTextColor = Color.White
)

@Composable
fun TextInput(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, minLines: Int = 1, maxLines: Int = 5) {
    BasicTextField(
        value, onChange, modifier, textStyle = TextStyle(color = Color.White, fontSize = 15.sp), cursorBrush = SolidColor(Accent),
        minLines = minLines, maxLines = maxLines,
        decorationBox = { inner -> Box(contentAlignment = Alignment.CenterStart) { if (value.isEmpty()) Text(hint, color = Dim, fontSize = 15.sp); inner() } }
    )
}

@Composable
fun ScreenTitle(title: String, sub: String = "", actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            if (sub.isNotEmpty()) Text(sub, color = Dim, fontSize = 13.sp)
        }
        actions()
    }
}

@Composable
fun GlassCard(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().glass().padding(14.dp)) {
        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = Accent)
        Spacer(Modifier.height(6.dp))
        content()
    }
}

private val navItems = listOf(P.Chat to "Чат", P.Chip to "Система", P.Ext to "Модули", P.Spark to "Генератор", P.Folder to "Файлы", P.Gear to "Опции")

@Composable
fun FloatNav(tab: Int, onTab: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
            .glass(26.dp, Color(0xE60E1424)).padding(vertical = 6.dp)
    ) {
        navItems.forEachIndexed { i, (icon, label) ->
            val sel = i == tab
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(18.dp)).clickable { onTab(i) }.padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Ic(icon, tint = if (sel) Accent else Dim, sz = 22.dp)
                Text(label, fontSize = 10.sp, color = if (sel) Accent else Dim, maxLines = 1, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}
