package com.rootai

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Верхний «остров»: капсула в покое, расширяется при работе агента и запросе подтверждения (spring). */
@Composable
fun Island(vm: VM, lite: Boolean, modifier: Modifier = Modifier) {
    val st = vm.island
    val expanded = st is IslandState.Confirm || st is IslandState.Error
    val r by animateDpAsState(if (expanded) 26.dp else 18.dp, spring(stiffness = Spring.StiffnessMedium), label = "r")
    val shape = RoundedCornerShape(r)
    Box(modifier.fillMaxWidth().statusBarsPadding().padding(top = 6.dp), contentAlignment = Alignment.TopCenter) {
        Box(
            Modifier
                .animateContentSize(spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow))
                .clip(shape).background(Color(0xF2000000)).border(1.dp, Color(0x33FFFFFF), shape)
        ) {
            AnimatedContent(
                targetState = st,
                contentKey = { it.kind },
                transitionSpec = { fadeIn(tween(140)) togetherWith fadeOut(tween(90)) },
                label = "island"
            ) { s -> IslandBody(s, vm, lite) }
        }
    }
}

@Composable
private fun IslandBody(s: IslandState, vm: VM, lite: Boolean) {
    when (s) {
        is IslandState.Idle -> Row(Modifier.padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(Color(0xFF4CD964)))
            Spacer(Modifier.width(8.dp))
            Text("RootAI", fontSize = 12.sp, color = Color(0xB3FFFFFF))
        }
        is IslandState.Working -> Row(Modifier.padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Dot(lite)
            Spacer(Modifier.width(8.dp))
            Text(s.text, fontSize = 12.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp))
            if (vm.busy) {
                Spacer(Modifier.width(10.dp))
                Text("✕", color = Color(0x99FFFFFF), fontSize = 13.sp, modifier = Modifier.clickable { vm.cancel() }.padding(2.dp))
            }
        }
        is IslandState.Confirm -> {
            val high = s.req.risk == "high"
            Column(Modifier.widthIn(max = 340.dp).padding(14.dp)) {
                Text(if (high) "⛔ Опасное действие" else "⚠️ Подтвердите изменение", fontWeight = FontWeight.Bold, fontSize = 14.sp,
                    color = if (high) Color(0xFFFF8A80) else Color(0xFFFFD60A))
                Spacer(Modifier.height(6.dp))
                Text(s.req.summary, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Color(0xE6FFFFFF), maxLines = 7, overflow = TextOverflow.Ellipsis)
                if (high) {
                    Spacer(Modifier.height(4.dp))
                    Text("Может сломать систему или привести к потере данных. Решение за вами.", fontSize = 11.sp, color = Color(0xFFFF8A80))
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.answer(false) }, modifier = Modifier.weight(1f)) { Text("Отказаться") }
                    Button(
                        onClick = { vm.answer(true) }, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = if (high) Color(0xFFD32F2F) else MaterialTheme.colorScheme.primary)
                    ) { Text(if (high) "Всё равно" else "Выполнить") }
                }
            }
        }
        is IslandState.Error -> Text("⚠️ ${s.text}", fontSize = 12.sp, color = Color(0xFFFF8A80), modifier = Modifier.widthIn(max = 300.dp).padding(horizontal = 16.dp, vertical = 10.dp))
    }
}

@Composable
private fun Dot(lite: Boolean) {
    if (lite) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(Color(0xFF7AA2FF)))
    } else {
        val t = rememberInfiniteTransition(label = "pulse")
        val a by t.animateFloat(0.3f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "a")
        // alpha читается в фазе отрисовки — без рекомпозиций
        Box(Modifier.size(8.dp).graphicsLayer { alpha = a }.clip(CircleShape).background(Color(0xFF7AA2FF)))
    }
}
