package com.rootai

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private fun JSONObject.str(k: String): String = if (isNull(k) || !has(k)) "—" else get(k).toString()

private fun Context.findActivity(): Activity? {
    var c = this
    while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return null
}

// ───────────── Корень ─────────────
@Composable
fun AppRoot(vm: VM) {
    val ctx = LocalContext.current
    var lite by remember { mutableStateOf(Perf.lite(ctx)) }
    var promptText by remember { mutableStateOf<String?>(null) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val blur = promptText != null && Perf.blurAllowed(ctx)   // blur — только для статичной модалки и не в Lite
    CompositionLocalProvider(LocalContentColor provides Color(0xFFE8ECF4)) {
        Box(Modifier.fillMaxSize().background(BgBrush)) {
            val g = vm.gate
            if (g !is Gate.Ready) { GateScreen(vm, g) } else {
                Column(Modifier.fillMaxSize().then(if (blur) Modifier.blur(14.dp) else Modifier)) {
                    Box(Modifier.weight(1f).fillMaxWidth().statusBarsPadding().padding(top = 46.dp)) {
                        when (tab) {
                            0 -> ChatScreen(vm)
                            1 -> SystemScreen(vm)
                            2 -> ModulesScreen(vm)
                            3 -> GeneratorScreen(vm)
                            4 -> FilesScreen(vm)
                            else -> SettingsScreen(vm, onLite = { lite = Perf.lite(ctx) }, onPrompt = { promptText = it })
                        }
                    }
                    FloatNav(tab) { tab = it }
                }
                Island(vm, lite)
                promptText?.let { GlassModal(it) { promptText = null } }
            }
        }
    }
}

@Composable
fun GlassModal(text: String, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color(0x99000000)).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
        Column(Modifier.padding(20.dp).glass(20.dp, Color(0xF2141A28)).clickable(onClick = {}).padding(18.dp)) {
            Text("System Prompt", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Spacer(Modifier.height(8.dp))
            Box(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) { Text(text, fontSize = 12.sp, color = Dim) }
            Spacer(Modifier.height(8.dp))
            GhostBtn("Закрыть", onClose, Modifier.align(Alignment.End))
        }
    }
}

// ───────────── Экран проверки root ─────────────
@Composable
fun GateScreen(vm: VM, g: Gate) {
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (g is Gate.Failed) {
            Box(Modifier.size(84.dp).clip(CircleShape).background(AccentBrush), contentAlignment = Alignment.Center) { Ic(P.Lock, tint = Ink, sz = 40.dp) }
            Spacer(Modifier.height(16.dp))
            Text("Нужен root-доступ", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Box(Modifier.fillMaxWidth().glass().padding(16.dp)) {
                Text(when (g.kind) {
                    Kind.NO_SU -> "Менеджер root не найден (Magisk, KernelSU или APatch). Установите его и перезагрузите телефон."
                    Kind.DENIED -> "Приложение не получило root. Нажмите «Запросить снова» и выберите «Разрешить». Если root уже разрешён в Magisk, а проверка не проходит — смотрите подробности ниже."
                    Kind.TIMEOUT -> "Root-менеджер не ответил за 30 секунд. Откройте Magisk → «Суперпользователь», разрешите RootAI и повторите."
                    Kind.DAEMON -> "Root есть, но системный демон не запустился."
                }, textAlign = TextAlign.Center, color = Dim, fontSize = 14.sp, modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(20.dp))
            GradBtn("Запросить снова", { vm.connect() }, icon = P.Refresh)
            if (g.detail.isNotBlank()) {
                Spacer(Modifier.height(16.dp))
                Text("Подробности", fontSize = 12.sp, color = Dim)
                Box(Modifier.fillMaxWidth().heightIn(max = 180.dp).glass(12.dp).padding(10.dp).verticalScroll(rememberScrollState())) {
                    Text(g.detail, fontFamily = Mono, fontSize = 11.sp)
                }
            }
        } else {
            CircularProgressIndicator(color = Accent)
            Spacer(Modifier.height(16.dp))
            Text(
                if (g is Gate.Starting) "Запускаю системный демон…"
                else if (Store.rootGranted) "Проверяю root…" else "Запрашиваю root-доступ…\nПодтвердите запрос в окне root-менеджера",
                textAlign = TextAlign.Center, color = Dim
            )
        }
    }
}

// ───────────── Чат ─────────────
private val problems = listOf(
    "Батарея" to "battery", "Wi-Fi" to "wifi", "Bluetooth" to "bluetooth", "Камера" to "camera",
    "Лаги" to "performance", "Вылеты" to "crashes", "Звук" to "audio", "Сеть" to "mobile", "GPS" to "gps"
)

private suspend fun launchEyes(ctx: Context, vm: VM, onMsg: (String) -> Unit) {
    if (!Settings.canDrawOverlays(ctx)) {
        onMsg("Выдаю разрешение «поверх других окон» через root…")
        try {
            vm.tool("run_shell", JSONObject().put("command", "appops set ${ctx.packageName} SYSTEM_ALERT_WINDOW allow")
                .put("reason", "разрешение для плавающего окна"), confirmed = true)
        } catch (_: Exception) {}
        delay(500)
    }
    if (!Settings.canDrawOverlays(ctx)) {
        ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        onMsg("Включите «Поверх других окон» для RootAI и нажмите кнопку снова.")
        return
    }
    Bridge.vm = vm
    ctx.startService(Intent(ctx, OverlayService::class.java))
    onMsg("")
    ctx.findActivity()?.moveTaskToBack(true)
}

@Composable
fun ChatScreen(vm: VM) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var voiceMode by remember { mutableIntStateOf(if (Store.voiceMode) 1 else 0) }
    var note by remember { mutableStateOf("") }
    val voice = remember { Voice(ctx) { txt -> if (Store.voiceMode) vm.send(txt) else input = txt } }
    DisposableEffect(Unit) { onDispose { voice.release() } }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) voice.start() }
    fun mic() {
        if (voice.listening) { voice.stop(); return }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) voice.start()
        else perm.launch(Manifest.permission.RECORD_AUDIO)
    }
    val list = rememberLazyListState()
    LaunchedEffect(vm.chat.size) { if (vm.chat.isNotEmpty()) list.scrollToItem(vm.chat.size - 1) }

    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Чат", "ИИ-агент вашего телефона") {
            GhostBtn("Глаза ИИ", { scope.launch { launchEyes(ctx, vm) { note = it } } }, icon = P.Eye)
            IconBtn(P.Delete, { vm.reset() }, tint = Dim)
        }
        if (note.isNotBlank()) Text(note, color = Warn, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
        if (vm.chat.isEmpty()) {
            Column(Modifier.weight(1f).fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(68.dp).clip(CircleShape).background(AccentBrush), contentAlignment = Alignment.Center) { Ic(P.Spark, tint = Ink, sz = 34.dp) }
                Spacer(Modifier.height(14.dp))
                Text("Что починить?", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("Выберите проблему или опишите её — агент соберёт диагностику именно для вашего устройства.", color = Dim, fontSize = 13.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    problems.forEach { (t, a) ->
                        Text(t, fontSize = 13.sp, modifier = Modifier.clip(RoundedCornerShape(18.dp)).clickable {
                            vm.send("Почини: $t. Область диагностики: $a. Сначала собери данные (sys_snapshot, logcat, dumpsys), найди причину именно для моей модели и прошивки, предложи план, затем исправь (с подтверждением) и объясни, что сделал.")
                        }.glass(18.dp).padding(horizontal = 16.dp, vertical = 9.dp))
                    }
                }
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(vm.chat, key = { it.id }, contentType = { it::class }) { MsgView(it) }
            }
        }
        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Seg(listOf("Текст", "Голос"), voiceMode) { voiceMode = it; Store.voiceMode = it == 1 }
        }
        if (voiceMode == 1) {
            GradBtn(if (voice.listening) "Слушаю… ${voice.partial}" else "Нажмите и говорите", { mic() }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), enabled = !vm.busy, icon = P.Mic)
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).glass(28.dp).padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                TextInput(input, { input = it }, "Что сделать с телефоном?", Modifier.weight(1f))
                IconBtn(P.Mic, { mic() }, tint = if (voice.listening) Accent else Dim)
                Box(Modifier.size(40.dp).clip(CircleShape).background(if (!vm.busy && input.isNotBlank()) AccentBrush else SolidColorBg)
                    .clickable(enabled = !vm.busy && input.isNotBlank()) { vm.send(input); input = "" }, contentAlignment = Alignment.Center) {
                    Ic(P.Send, tint = Ink, sz = 18.dp)
                }
            }
        }
    }
}

private val SolidColorBg = androidx.compose.ui.graphics.SolidColor(Color(0x22FFFFFF))

@Composable
fun MsgView(m: Chat) {
    val clip = LocalClipboardManager.current
    when (m) {
        is UserMsg -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Box(Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)).background(AccentBrush).padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(m.text, color = Ink, fontSize = 15.sp)
            }
        }
        is AiMsg -> Box(Modifier.fillMaxWidth().glass().pointerInput(m.id) { detectTapGestures(onLongPress = { clip.setText(AnnotatedString(m.text)) }) }.padding(14.dp)) {
            Text(m.text, fontSize = 15.sp)
        }
        is ToolMsg -> ToolCard(m)
    }
}

@Composable
fun ToolCard(m: ToolMsg) {
    var open by remember(m.id) { mutableStateOf(false) }
    val sc = when (m.status) { "done" -> Ok; "error" -> Bad; "denied" -> Warn; else -> Accent }
    val rc = when (m.risk) { "high" -> Bad; "medium" -> Warn; else -> Ok }
    val rt = when (m.risk) { "high" -> "опасно"; "medium" -> "изменение"; else -> "чтение" }
    Column(Modifier.fillMaxWidth().glass(14.dp).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(m.name, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, fontFamily = Mono)
            Tag(rt, rc); Tag(m.status, sc)
        }
        Spacer(Modifier.height(4.dp))
        Text(m.summary, fontFamily = Mono, fontSize = 12.sp, color = Dim)
        if (m.output.isNotBlank()) {
            Text(if (open) "Скрыть вывод" else "Показать вывод", fontSize = 12.sp, color = Accent, modifier = Modifier.clickable { open = !open }.padding(vertical = 6.dp))
            if (open) Text(m.output, fontFamily = Mono, fontSize = 11.sp, modifier = Modifier.horizontalScroll(rememberScrollState()))
        }
    }
}

// ───────────── Система (по запросу, без поллинга) ─────────────
@Immutable data class SnapUi(val load: String, val freqs: String, val total: Int, val used: Int, val zram: String,
                             val temps: List<String>, val battery: String, val wake: List<String>)
@Immutable data class BackupUi(val id: String, val kind: String, val target: String)

private fun parseSnap(s: JSONObject): SnapUi {
    val mem = s.optJSONObject("mem")
    val total = mem?.optInt("MemTotal_mb") ?: 0
    val avail = mem?.optInt("MemAvailable_mb") ?: 0
    val z = s.optJSONObject("zram")
    val f = s.optJSONArray("cpu_mhz")
    val b = s.optJSONObject("battery")
    return SnapUi(
        s.str("load"), if (f != null && f.length() > 0) (0 until f.length()).joinToString(" ") { f.get(it).toString() } else "",
        total, total - avail,
        if (z != null) "${z.str("algo")} · диск ${z.str("disksize_mb")} МБ · сжато ${z.str("compr_mb")} из ${z.str("orig_mb")} МБ" else "",
        s.optJSONArray("temps")?.objects().orEmpty().sortedByDescending { it.optDouble("c") }.take(6).map { "${it.str("zone")}: ${it.str("c")} °C" },
        if (b != null) "${b.str("capacity")} % · ${b.str("status")} · здоровье ${b.str("health")}" else "",
        s.optJSONArray("wakelocks")?.objects().orEmpty().map { "${it.str("name")}: ${it.optLong("total_ms") / 1000} с ×${it.str("count")}" }
    )
}

@Composable
fun SystemScreen(vm: VM) {
    val scope = rememberCoroutineScope()
    var snap by remember { mutableStateOf<SnapUi?>(null) }
    var backups by remember { mutableStateOf<List<BackupUi>>(emptyList()) }
    var msg by remember { mutableStateOf("") }
    fun refresh() {
        scope.launch {
            try {
                val sn = JSONObject((vm.call("sys.snapshot") as JSONObject).getString("text"))
                val bk = vm.call("backup.list") as JSONArray
                snap = withContext(Dispatchers.Default) { parseSnap(sn) }
                backups = bk.objects().map { BackupUi(it.optString("id"), it.optString("kind"), it.optString("target")) }
                msg = ""
            } catch (e: Exception) { msg = e.message ?: "ошибка" }
        }
    }
    LaunchedEffect(Unit) { refresh() }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Система", "Данные читаются по запросу") { IconBtn(P.Refresh, { refresh() }) }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (msg.isNotBlank()) Text(msg, color = Warn, fontSize = 12.sp)
            snap?.let { s ->
                GlassCard("CPU") {
                    Text("Нагрузка: ${s.load}", fontSize = 13.sp)
                    if (s.freqs.isNotEmpty()) Text("Частоты, МГц: ${s.freqs}", fontSize = 12.sp, color = Dim)
                }
                if (s.total > 0) GlassCard("RAM") {
                    Text("Занято ${s.used} из ${s.total} МБ", fontSize = 13.sp)
                    LinearProgressIndicator(progress = { (s.used.toFloat() / s.total).coerceIn(0f, 1f) }, color = Accent, trackColor = Color(0x22FFFFFF), modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                }
                if (s.zram.isNotEmpty()) GlassCard("zRAM") { Text(s.zram, fontSize = 13.sp) }
                if (s.temps.isNotEmpty()) GlassCard("Температуры") { s.temps.forEach { Text(it, fontSize = 13.sp) } }
                if (s.battery.isNotEmpty()) GlassCard("Батарея") { Text(s.battery, fontSize = 13.sp) }
                if (s.wake.isNotEmpty()) GlassCard("Wakelocks (топ)") { s.wake.forEach { Text(it, fontSize = 12.sp, color = Dim) } }
            }
            GlassCard("Бэкапы (откат изменений)") {
                if (backups.isEmpty()) Text("Пока нет", color = Dim, fontSize = 13.sp)
                backups.forEach { b ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(b.kind, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Text(b.target, fontFamily = Mono, fontSize = 11.sp, color = Dim)
                        }
                        GhostBtn("Откатить", {
                            scope.launch {
                                try { msg = (vm.call("backup.rollback", JSONObject().put("id", b.id)) as JSONObject).optString("text"); refresh() }
                                catch (e: Exception) { msg = e.message ?: "ошибка" }
                            }
                        }, icon = P.Undo)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

// ───────────── Модули Magisk (оптимизировано) ─────────────
@Composable
fun ModulesScreen(vm: VM) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { vm.loadModules() }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                msg = "Установка…"
                val f = File(ctx.cacheDir, "m.zip")
                withContext(Dispatchers.IO) { ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } } }
                msg = vm.tool("module_install", JSONObject().put("path", f.path), confirmed = true).second.takeLast(1200)
                f.delete(); vm.loadModules(true)
            } catch (e: Exception) { msg = e.message ?: "ошибка" }
        }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Модули", "Magisk") {
            IconBtn(P.Refresh, { vm.loadModules(true) })
            GhostBtn("Установить", { pick.launch(arrayOf("application/zip", "application/octet-stream")) }, icon = P.Add)
        }
        Text("Изменения вступают в силу после перезагрузки. Каждое действие пишет бэкап (вкладка «Система»).", fontSize = 12.sp, color = Dim, modifier = Modifier.padding(horizontal = 16.dp))
        if (msg.isNotBlank()) Text(msg, fontFamily = Mono, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        if (vm.modulesError.isNotBlank()) Text(vm.modulesError, color = Warn, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(vm.modules, key = { it.id }, contentType = { "mod" }) { m ->
                ModRow(m, vm::setModule)
            }
        }
    }
}

@Composable
private fun ModRow(m: ModUi, onAction: (String, String) -> Unit) {
    Row(Modifier.fillMaxWidth().glass(14.dp).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(m.name + if (m.removing) " (будет удалён)" else "", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1)
            Text("v${m.version} · ${m.author} · ${m.id}", fontSize = 11.sp, color = Dim, maxLines = 1)
            if (m.desc.isNotBlank()) Text(m.desc, fontSize = 12.sp, color = Dim, maxLines = 2)
        }
        Toggle(m.enabled) { on -> onAction(m.id, if (on) "enable" else "disable") }
        IconBtn(if (m.removing) P.Undo else P.Delete, { onAction(m.id, if (m.removing) "undo_remove" else "remove") }, tint = if (m.removing) Accent else Bad)
    }
}

// ───────────── Генератор модулей через ИИ ─────────────
private fun moduleProp(g: GenModule) =
    "id=${g.id}\nname=${g.name.replace("\n", " ")}\nversion=1.0\nversionCode=1\nauthor=RootAI\ndescription=${g.description.replace("\n", " ")}\n"

private suspend fun exportZip(ctx: Context, uri: Uri, g: GenModule): String = withContext(Dispatchers.IO) {
    try {
        ctx.contentResolver.openOutputStream(uri)!!.use { os ->
            ZipOutputStream(os).use { z ->
                z.putNextEntry(ZipEntry("module.prop")); z.write(moduleProp(g).toByteArray()); z.closeEntry()
                g.files.forEach { z.putNextEntry(ZipEntry(it.path)); z.write(it.content.toByteArray()); z.closeEntry() }
            }
        }
        "Архив сохранён. Его можно установить через Magisk или вкладку «Модули»."
    } catch (e: Exception) { "Не удалось сохранить: ${e.message}" }
}

@Composable
fun GeneratorScreen(vm: VM) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var req by remember { mutableStateOf("") }
    var tweak by remember { mutableStateOf("") }
    var confirmInstall by remember { mutableStateOf(false) }
    val voice = remember { Voice(ctx) { t -> if (vm.gen == null) req = t else tweak = t } }
    DisposableEffect(Unit) { onDispose { voice.release() } }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) voice.start() }
    fun mic() {
        if (voice.listening) { voice.stop(); return }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) voice.start()
        else perm.launch(Manifest.permission.RECORD_AUDIO)
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val g = vm.gen
        if (uri != null && g != null) scope.launch { vm.genNote = exportZip(ctx, uri, g) }
    }
    val g = vm.gen

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ScreenTitle("Генератор", "Magisk-модуль по вашему описанию")
        Column(Modifier.fillMaxWidth().glass().padding(14.dp)) {
            TextInput(req, { req = it }, "Например: поставь swappiness 60 и отключи лишние логи ядра при загрузке", Modifier.fillMaxWidth().heightIn(min = 72.dp), minLines = 3, maxLines = 8)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconBtn(P.Mic, { mic() }, tint = if (voice.listening) Accent else Dim)
                GradBtn("Сгенерировать", { vm.generate(req, false) }, Modifier.weight(1f), enabled = !vm.genBusy && req.isNotBlank(), icon = P.Spark)
            }
        }
        if (vm.genBusy) {
            LinearProgressIndicator(color = Accent, trackColor = Color(0x22FFFFFF), modifier = Modifier.fillMaxWidth())
            Text("ИИ пишет модуль…", color = Dim, fontSize = 13.sp)
        }
        if (vm.genError.isNotBlank()) Column(Modifier.fillMaxWidth().glass(14.dp, Color(0x22F87171)).padding(12.dp)) {
            Text("Не получилось", fontWeight = FontWeight.SemiBold, color = Bad)
            Text(vm.genError, fontSize = 12.sp, fontFamily = Mono)
        }
        if (g != null) {
            Column(Modifier.fillMaxWidth().glass().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(g.name, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
                    Tag(g.id, Accent)
                }
                if (g.description.isNotBlank()) Text(g.description, fontSize = 14.sp)
                if (g.notes.isNotBlank()) Text(g.notes, fontSize = 12.sp, color = Dim)
                if (g.warnings.isEmpty()) Tag("Автоанализ: опасных шаблонов не найдено", Ok)
                else Column(Modifier.fillMaxWidth().glass(12.dp, Color(0x22F87171)).padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) { Ic(P.Warning, tint = Bad, sz = 16.dp); Spacer(Modifier.width(6.dp)); Text("Автоанализ нашёл подозрительное", fontWeight = FontWeight.SemiBold, color = Bad, fontSize = 13.sp) }
                    g.warnings.forEach { Text("• $it", fontSize = 12.sp) }
                }
                g.files.forEach { f -> FileBlock(f) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GradBtn("Установить", { confirmInstall = true }, Modifier.weight(1f), icon = P.Download)
                    GhostBtn("Экспорт .zip", { export.launch("${g.id}.zip") }, icon = P.Code)
                }
                if (vm.genNote.isNotBlank()) Text(vm.genNote, fontSize = 12.sp, fontFamily = Mono, color = Ok)
            }
            Column(Modifier.fillMaxWidth().glass().padding(14.dp)) {
                TextInput(tweak, { tweak = it }, "Что изменить в модуле?", Modifier.fillMaxWidth(), minLines = 2, maxLines = 5)
                Spacer(Modifier.height(8.dp))
                GhostBtn("Доработать", { vm.generate(tweak, true); tweak = "" }, icon = P.Refresh)
            }
        }
        Spacer(Modifier.height(12.dp))
    }
    if (confirmInstall) AlertDialog(
        onDismissRequest = { confirmInstall = false },
        title = { Text("Установить модуль?") },
        text = { Text("Скрипты модуля выполняются от root при каждой загрузке телефона. Убедитесь, что вы прочитали код выше. Бэкап не нужен: модуль можно отключить или удалить во вкладке «Модули».") },
        confirmButton = { TextButton({ confirmInstall = false; vm.installGen() }) { Text("Установить") } },
        dismissButton = { TextButton({ confirmInstall = false }) { Text("Отмена") } }
    )
}

@Composable
private fun FileBlock(f: GenFile) {
    var open by remember(f.path) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().glass(12.dp)) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Ic(P.Code, tint = Accent, sz = 16.dp); Spacer(Modifier.width(8.dp))
            Text(f.path, fontFamily = Mono, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text("${f.content.length} симв.", fontSize = 11.sp, color = Dim)
        }
        if (open) Box(Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(10.dp)) {
            Text(f.content, fontFamily = Mono, fontSize = 11.sp)
        }
    }
}

// ───────────── Файлы ─────────────
@Composable
fun FilesScreen(vm: VM) {
    val scope = rememberCoroutineScope()
    var path by remember { mutableStateOf("/data/adb/modules") }
    var entries by remember { mutableStateOf<List<Pair<Boolean, String>>>(emptyList()) }
    var err by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf("") }
    var info by remember { mutableStateOf("") }
    fun load(p: String) {
        scope.launch {
            try {
                val (ok, out) = vm.tool("list_dir", JSONObject().put("path", p))
                if (ok) {
                    path = p; err = ""
                    entries = withContext(Dispatchers.Default) { out.lines().filter { it.isNotBlank() }.map { l -> val f = l.split("\t"); (f[0] == "d") to f.getOrElse(1) { "" } } }
                } else err = out
            } catch (e: Exception) { err = e.message ?: "ошибка" }
        }
    }
    LaunchedEffect(Unit) { load(path) }

    val e = editing
    if (e != null) {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            Text(e, fontFamily = Mono, fontSize = 12.sp, color = Dim)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(text, { text = it }, Modifier.weight(1f).fillMaxWidth(), colors = fieldColors(), shape = RoundedCornerShape(14.dp),
                textStyle = androidx.compose.ui.text.TextStyle(fontFamily = Mono, fontSize = 12.sp))
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GradBtn("Сохранить", {
                    scope.launch {
                        try {
                            val (ok, out) = vm.tool("write_file", JSONObject().put("path", e).put("content", text), confirmed = true)
                            info = if (ok) "Сохранено. $out" else "Ошибка: $out"
                        } catch (ex: Exception) { info = ex.message ?: "ошибка" }
                    }
                })
                GhostBtn("Закрыть", { editing = null; info = "" })
            }
            if (info.isNotBlank()) Text(info, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            ScreenTitle("Файлы", "Просмотр и правка (с автобэкапом)")
            Column(Modifier.padding(horizontal = 12.dp)) {
                OutlinedTextField(path, { path = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Путь") }, colors = fieldColors(), shape = RoundedCornerShape(14.dp))
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GradBtn("Перейти", { load(path) })
                    GhostBtn("Вверх", { load(path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }) }, icon = P.Up)
                }
                if (err.isNotBlank()) Text(err, color = Bad, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                items(entries, key = { it.second }, contentType = { it.first }) { (dir, name) ->
                    val full = if (path.endsWith("/")) path + name else "$path/$name"
                    Row(Modifier.fillMaxWidth().clickable {
                        if (dir) load(full)
                        else scope.launch {
                            try { val (ok, out) = vm.tool("read_file", JSONObject().put("path", full)); if (ok) { text = out; editing = full } else err = out }
                            catch (ex: Exception) { err = ex.message ?: "ошибка" }
                        }
                    }.padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                        Ic(if (dir) P.Folder else P.Code, tint = if (dir) Accent else Dim, sz = 20.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(name, fontSize = 14.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

// ───────────── Настройки ─────────────
@Composable
fun SettingsScreen(vm: VM, onLite: () -> Unit, onPrompt: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var prov by remember { mutableStateOf(Store.provider) }
    var key by remember(prov) { mutableStateOf(Store.key(prov)) }
    var model by remember(prov) { mutableStateOf(Store.model(prov)) }
    var base by remember(prov) { mutableStateOf(Store.base(prov)) }
    var san by remember { mutableStateOf(Store.sanitize) }
    var lite by remember { mutableIntStateOf(Store.liteMode) }
    var status by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("Настройки")
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassCard("ИИ-провайдер") {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Providers.ids.forEach { id -> FilterChip(prov == id, { prov = id }, { Text(Providers.title(id)) }) }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), colors = fieldColors(), shape = RoundedCornerShape(14.dp),
                    label = { Text(if (prov == "local") "API-ключ (необязательно)" else "API-ключ") },
                    visualTransformation = PasswordVisualTransformation(), singleLine = true)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth(), colors = fieldColors(), shape = RoundedCornerShape(14.dp),
                    label = { Text(if (prov == "polza") "Модель (ID из каталога Polza.ai)" else "Модель") }, singleLine = true)
                if (prov == "openai" || prov == "polza" || prov == "local") {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(base, { base = it }, Modifier.fillMaxWidth(), colors = fieldColors(), shape = RoundedCornerShape(14.dp),
                        label = { Text("Base URL (OpenAI-совместимый)") }, singleLine = true)
                }
                Spacer(Modifier.height(12.dp))
                GradBtn("Сохранить", {
                    Store.provider = prov; Store.save(prov, key, model, base); vm.applyConfig()
                    key = key.trim(); model = model.trim(); base = base.trim().ifEmpty { Providers.defBase(prov) }
                    status = "Сохранено. Ключ передан демону (хранится только в его памяти)."
                }, Modifier.fillMaxWidth(), icon = P.Check)
            }
            GlassCard("Приватность и производительность") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Скрывать IMEI, MAC, e-mail, серийник перед отправкой ИИ", fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Toggle(san) { san = it; Store.sanitize = it; vm.applyConfig() }
                }
                Spacer(Modifier.height(10.dp))
                Text("Режим графики", fontSize = 13.sp, color = Dim)
                Spacer(Modifier.height(6.dp))
                Seg(listOf("Авто", "Lite", "Полный"), lite) { lite = it; Store.liteMode = it; onLite() }
            }
            GlassCard("Сервис") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GhostBtn("System Prompt", { scope.launch { try { onPrompt((vm.call("agent.prompt") as JSONObject).getString("text")) } catch (e: Exception) { status = e.message ?: "ошибка" } } }, icon = P.Code)
                    GhostBtn("Переподключить", { vm.connect() }, icon = P.Refresh)
                }
            }
            if (status.isNotBlank()) Text(status, fontSize = 13.sp, color = Ok)
            Text("Диалог и логи отправляются выбранному провайдеру напрямую из root-демона. Для полной приватности используйте локальную модель.", fontSize = 12.sp, color = Dim)
            Spacer(Modifier.height(8.dp))
        }
    }
}
