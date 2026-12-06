package com.rootai

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

class VM(private val app: Application) : AndroidViewModel(app) {
    var gate by mutableStateOf<Gate>(Gate.Checking)
    val chat = mutableStateListOf<Chat>()
    var island by mutableStateOf<IslandState>(IslandState.Idle)
    var busy by mutableStateOf(false)

    // Модули (кэш: не перечитываем при каждом переключении вкладки)
    var modules by mutableStateOf<List<ModUi>>(emptyList())
    var modulesLoaded by mutableStateOf(false)
    var modulesError by mutableStateOf("")
    // Генератор модулей
    var gen by mutableStateOf<GenModule?>(null)
    var genBusy by mutableStateOf(false)
    var genError by mutableStateOf("")
    var genNote by mutableStateOf("")

    private var rpc: Rpc? = null
    private val lock = Mutex()
    private var seq = 0L
    private var bgJob: Job? = null

    init { connect() }

    // ───── Root-гейт + запуск демона ─────
    fun connect() {
        gate = Gate.Checking
        viewModelScope.launch {
            val r = RootGate.check()
            if (r.kind != null) { Store.rootGranted = false; gate = Gate.Failed(r.kind, r.detail); return@launch }
            Store.rootGranted = true
            gate = Gate.Starting
            try { ensure(); gate = Gate.Ready }
            catch (e: Exception) { gate = Gate.Failed(Kind.DAEMON, e.message ?: "") }
        }
    }

    private suspend fun ensure(): Rpc = lock.withLock {
        rpc?.let { if (it.alive) return it }
        val t = Launcher.open(app)
        val r = Rpc(t, { e -> viewModelScope.launch { onEvent(e) } }, { viewModelScope.launch { onClosed() } })
        r.start(viewModelScope)
        val hello = r.call("hello", timeoutMs = 10_000) as JSONObject
        if (!hello.optBoolean("root")) { r.close(); throw IllegalStateException("Демон запущен без root (euid=${hello.optInt("euid")})") }
        rpc = r
        pushConfig(r)
        r
    }

    private suspend fun pushConfig(r: Rpc) {
        val p = Store.provider
        r.call("config.set", JSONObject().put("provider", p).put("key", Store.key(p).trim()).put("model", Store.model(p).trim())
            .put("base", Store.base(p).trim()).put("sanitize", Store.sanitize))
    }
    fun applyConfig() { viewModelScope.launch { try { pushConfig(ensure()) } catch (_: Exception) {} } }

    private fun onClosed() {
        if (busy) { busy = false; island = IslandState.Error("Связь с демоном потеряна") }
    }

    /** Фон: через 20 с закрываем соединение — демон сам выходит, ни RAM, ни CPU, ни батареи. */
    fun onBackground() {
        bgJob?.cancel()
        bgJob = viewModelScope.launch { delay(20_000); if (!busy && !Bridge.overlayActive) { rpc?.close(); rpc = null } }
    }
    fun onForeground() { bgJob?.cancel() }

    suspend fun call(method: String, params: JSONObject = JSONObject(), timeoutMs: Long = 60_000): Any? =
        ensure().call(method, params, timeoutMs)

    /** Прямой вызов инструмента из UI. confirmed=true — пользователь явно нажал кнопку действия. */
    suspend fun tool(name: String, args: JSONObject = JSONObject(), confirmed: Boolean = false): Pair<Boolean, String> {
        val r = call("tool.call", JSONObject().put("name", name).put("args", args).put("confirmed", confirmed)) as JSONObject
        return r.optBoolean("ok") to r.optString("text")
    }

    // ───── Агент ─────
    fun send(text: String, screen: Boolean = false) {
        if (busy || text.isBlank() || gate != Gate.Ready) return
        busy = true
        chat.add(UserMsg(seq++, if (screen) "[экран] $text" else text))
        island = IslandState.Working("Отправляю…")
        viewModelScope.launch {
            try { call("agent.send", JSONObject().put("text", text).put("screen", screen)) }
            catch (e: Exception) { fail(e.message ?: "ошибка") }
        }
    }
    fun cancel() { viewModelScope.launch { try { call("agent.cancel") } catch (_: Exception) {} } }
    fun reset() { chat.clear(); viewModelScope.launch { try { call("agent.reset") } catch (_: Exception) {} } }

    fun answer(approve: Boolean) {
        val st = island as? IslandState.Confirm ?: return
        island = IslandState.Working(if (approve) "Выполняю…" else "Отклонено")
        viewModelScope.launch {
            try { call("agent.confirm", JSONObject().put("id", st.req.id).put("approve", approve)) } catch (_: Exception) {}
        }
    }

    private fun fail(msg: String) {
        busy = false
        chat.add(AiMsg(seq++, "⚠️ $msg"))
        island = IslandState.Error(msg.take(80))
        viewModelScope.launch { delay(3500); if (island is IslandState.Error) island = IslandState.Idle }
    }

    private fun onEvent(e: JSONObject) {
        Bridge.overlay?.invoke(e)   // плавающее окно «Глаза ИИ»
        when (e.optString("t")) {
            "stage" -> if (island !is IslandState.Confirm) island = IslandState.Working(e.optString("text"))
            "text" -> chat.add(AiMsg(seq++, e.optString("text")))
            "tool" -> upsertTool(e)
            "confirm" -> {
                val req = ConfirmReq(e.optString("id"), e.optString("name"), e.optString("summary"), e.optString("risk"))
                island = IslandState.Confirm(req)
            }
            "error" -> fail(e.optString("text"))
            "done" -> { busy = false; if (island !is IslandState.Error) island = IslandState.Idle }
        }
    }

    private fun upsertTool(e: JSONObject) {
        val cid = e.optString("id")
        val idx = chat.indexOfFirst { it is ToolMsg && it.callId == cid }
        val old = if (idx >= 0) chat[idx] as ToolMsg else null
        val out = e.optString("output").ifEmpty { old?.output ?: "" }
        val m = ToolMsg(old?.id ?: seq++, cid, e.optString("name"), e.optString("summary"), e.optString("risk"), e.optString("status"), out)
        if (idx >= 0) chat[idx] = m else chat.add(m)
    }

    // ───── Модули ─────
    fun loadModules(force: Boolean = false) {
        if (modulesLoaded && !force) return
        viewModelScope.launch {
            try {
                val txt = tool("modules_list").second
                modules = withContext(Dispatchers.Default) {
                    JSONArray(txt).objects().map {
                        ModUi(it.optString("id"), it.optString("name").ifBlank { it.optString("id") }, it.optString("version"),
                            it.optString("author"), it.optString("desc"), it.optBoolean("enabled"), it.optBoolean("removing"))
                    }
                }
                modulesLoaded = true; modulesError = ""
            } catch (e: Exception) { modulesError = e.message ?: "ошибка" }
        }
    }

    fun setModule(id: String, action: String) {
        // оптимистичное обновление: интерфейс реагирует мгновенно
        modules = modules.map {
            if (it.id != id) it else when (action) {
                "enable" -> it.copy(enabled = true); "disable" -> it.copy(enabled = false)
                "remove" -> it.copy(removing = true); "undo_remove" -> it.copy(removing = false); else -> it
            }
        }
        viewModelScope.launch {
            try { tool("module_set", JSONObject().put("id", id).put("action", action), true) } catch (_: Exception) {}
            loadModules(true)
        }
    }

    // ───── Генератор модулей ─────
    private fun genToJson(g: GenModule) = JSONObject().put("id", g.id).put("name", g.name).put("description", g.description)
        .put("files", JSONArray().also { a -> g.files.forEach { a.put(JSONObject().put("path", it.path).put("content", it.content)) } })

    fun generate(request: String, revise: Boolean) {
        if (genBusy || request.isBlank()) return
        genBusy = true; genError = ""; genNote = ""
        viewModelScope.launch {
            try {
                val params = JSONObject().put("request", request)
                if (revise) gen?.let { params.put("previous", genToJson(it).toString()) }
                val r = call("module.generate", params, 240_000) as JSONObject
                val files = r.getJSONArray("files").objects().map { GenFile(it.optString("path"), it.optString("content")) }
                val warns = r.optJSONArray("warnings")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                gen = GenModule(r.optString("id"), r.optString("name"), r.optString("description"), r.optString("notes"), files, warns)
            } catch (e: Exception) { genError = e.message ?: "ошибка" }
            finally { genBusy = false }
        }
    }

    fun installGen() {
        val g = gen ?: return
        genNote = "Установка…"
        viewModelScope.launch {
            try {
                val (ok, t) = tool("create_module", JSONObject().put("id", g.id).put("name", g.name).put("description", g.description)
                    .put("files", genToJson(g).getJSONArray("files")), true)
                genNote = if (ok) "Готово. Перезагрузите телефон, чтобы модуль заработал.\n$t" else "Ошибка: $t\n(если модуль с таким id уже есть — измените запрос или удалите старый во вкладке «Модули»)"
                if (ok) loadModules(true)
            } catch (e: Exception) { genNote = "Ошибка: ${e.message}" }
        }
    }

    override fun onCleared() { if (Bridge.vm === this) Bridge.vm = null; rpc?.close() }
}

fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
