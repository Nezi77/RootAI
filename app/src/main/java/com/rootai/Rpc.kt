package com.rootai

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

// ───────────── Проверка root ─────────────
enum class Kind { NO_SU, DENIED, TIMEOUT, DAEMON }
class RootResult(val kind: Kind?, val detail: String = "")

object RootGate {
    private val bins = listOf("su", "/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su")

    private fun ok(out: String) = out.lines().any { val t = it.trim(); t == "0" || t.startsWith("uid=0") }

    /**
     * Запрашивает root и проверяет uid=0. Два способа на каждый su: `su -c id` и команды через stdin.
     * Не зависает: 30 с на ответ менеджера. В detail — подробный журнал попыток (показывается на экране).
     */
    suspend fun check(): RootResult = withContext(Dispatchers.IO) {
        val log = StringBuilder()
        var started = false
        for (bin in bins) {
            for (mode in 0..1) {
                val p = try {
                    (if (mode == 0) ProcessBuilder(bin, "-c", "id") else ProcessBuilder(bin)).redirectErrorStream(true).start()
                } catch (e: IOException) { log.append("$bin: ${e.message}\n"); break }
                started = true
                try {
                    if (mode == 1) { p.outputStream.write("id\nexit\n".toByteArray()); p.outputStream.flush() }
                    p.outputStream.close()
                } catch (_: IOException) {}
                val code = withTimeoutOrNull(30_000) { runInterruptible { p.waitFor() } }
                if (code == null) { p.destroyForcibly(); log.append("$bin (режим $mode): нет ответа 30 с\n"); return@withContext RootResult(Kind.TIMEOUT, log.toString()) }
                val out = try { p.inputStream.bufferedReader().readText().trim() } catch (_: IOException) { "" }
                if (ok(out)) return@withContext RootResult(null, "$bin (режим $mode)")
                log.append("$bin (режим $mode): exit=$code, вывод: ${out.take(150).ifEmpty { "<пусто>" }}\n")
            }
        }
        RootResult(if (started) Kind.DENIED else Kind.NO_SU, log.toString().trim())
    }
}

// ───────────── Транспорт ─────────────
interface Transport { val input: InputStream; val output: OutputStream; fun close() }

class SockTransport(private val s: LocalSocket) : Transport {
    override val input: InputStream get() = s.inputStream
    override val output: OutputStream get() = s.outputStream
    override fun close() { try { s.close() } catch (_: IOException) {} }
}

class ProcTransport(private val p: Process) : Transport {
    override val input: InputStream get() = p.inputStream
    override val output: OutputStream get() = p.outputStream
    override fun close() { p.destroy() }
}

object Launcher {
    private var daemonProc: Process? = null

    private fun trySock(uid: Int): Transport? = try {
        val s = LocalSocket()
        s.connect(LocalSocketAddress("rootai.$uid", LocalSocketAddress.Namespace.ABSTRACT))
        SockTransport(s)
    } catch (_: IOException) { null }

    private fun drain(s: InputStream) {
        thread(isDaemon = true) {
            val b = ByteArray(1024)
            try { while (s.read(b) >= 0) { /* игнорируем */ } } catch (_: IOException) {}
        }
    }

    /** 1) подключиться к уже работающему демону; 2) запустить через su и подключиться по UDS; 3) запасной режим — stdio. */
    suspend fun open(ctx: Context): Transport = withContext(Dispatchers.IO) {
        val lib = File(ctx.applicationInfo.nativeLibraryDir, "librootaid.so")
        if (!lib.exists()) throw IOException("В сборку не попал демон (librootaid.so). Пересоберите приложение: Build > Rebuild Project. Gradle сам соберёт Rust-демон; если Rust/NDK не установлены, сообщение об этом будет в окне Build.")
        val uid = ctx.applicationInfo.uid
        trySock(uid)?.let { return@withContext it }

        daemonProc?.destroy()
        val p = ProcessBuilder("su", "-c", "exec '${lib.path}' --uid $uid").redirectErrorStream(true).start()
        daemonProc = p
        drain(p.inputStream)
        repeat(50) {
            trySock(uid)?.let { return@withContext it }
            delay(100)
        }
        p.destroy(); daemonProc = null

        val p2 = ProcessBuilder("su", "-c", "exec '${lib.path}' --stdio").start()
        drain(p2.errorStream)
        ProcTransport(p2)
    }
}

// ───────────── JSON-RPC клиент ─────────────
class RpcError(val code: Int, message: String) : Exception(message)

class Rpc(private val t: Transport, private val onEvent: (JSONObject) -> Unit, private val onClosed: () -> Unit) {
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<Any?>>()
    private val ids = AtomicLong(1)
    private val writer = BufferedWriter(OutputStreamWriter(t.output, Charsets.UTF_8))
    @Volatile var alive = true
        private set

    fun start(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            try {
                BufferedReader(InputStreamReader(t.input, Charsets.UTF_8)).forEachLine { handle(it) }
            } catch (_: IOException) {
            } finally {
                alive = false
                pending.values.forEach { it.completeExceptionally(IOException("Соединение с демоном закрыто")) }
                onClosed()
            }
        }
    }

    private fun handle(line: String) {
        val j = try { JSONObject(line) } catch (e: Exception) { return }
        if (j.has("method")) {
            if (j.getString("method") == "agent.event") onEvent(j.getJSONObject("params"))
            return
        }
        val d = pending.remove(j.optLong("id", -1)) ?: return
        if (j.has("error")) {
            val e = j.getJSONObject("error")
            d.completeExceptionally(RpcError(e.optInt("code"), e.optString("message")))
        } else d.complete(j.opt("result"))
    }

    suspend fun call(method: String, params: JSONObject = JSONObject(), timeoutMs: Long = 60_000): Any? {
        if (!alive) throw IOException("Демон не подключён")
        val id = ids.getAndIncrement()
        val d = CompletableDeferred<Any?>()
        pending[id] = d
        val msg = JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params).toString()
        try {
            withContext(Dispatchers.IO) { synchronized(writer) { writer.write(msg); writer.write("\n"); writer.flush() } }
            return withTimeout(timeoutMs) { d.await() }
        } finally { pending.remove(id) }
    }

    fun close() { alive = false; t.close() }
}
