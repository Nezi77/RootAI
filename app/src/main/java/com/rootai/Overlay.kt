package com.rootai

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.Base64
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

/** Связка сервиса плавающего окна с ViewModel (один процесс). */
object Bridge {
    @Volatile var vm: VM? = null
    @Volatile var overlay: ((JSONObject) -> Unit)? = null
    @Volatile var overlayActive = false
}

/**
 * Плавающее окно «Глаза ИИ» на обычных View (без Compose — минимум памяти и CPU):
 * миниатюра того, что видит ИИ, его текстовые ответы, ввод текстом/голосом и подтверждение действий.
 */
class OverlayService : Service() {
    private lateinit var wm: WindowManager
    private lateinit var lp: WindowManager.LayoutParams
    private var card: LinearLayout? = null
    private lateinit var body: LinearLayout
    private lateinit var thumb: ImageView
    private lateinit var status: TextView
    private lateinit var seen: TextView
    private lateinit var seenScroll: ScrollView
    private lateinit var confirmBox: LinearLayout
    private lateinit var confirmText: TextView
    private lateinit var input: EditText
    private lateinit var mic: TextView
    private var voice: Voice? = null
    private var bmp: Bitmap? = null
    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun bg(fill: Int, stroke: Int, r: Int) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(r).toFloat(); setStroke(dp(1), stroke)
    }

    private fun label(ctx: Context, t: String, sp: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
        text = t; textSize = sp; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(ctx: Context, t: String, fill: Int, textColor: Int, onClick: () -> Unit) = TextView(ctx).apply {
        text = t; textSize = 13f; setTextColor(textColor); gravity = Gravity.CENTER
        setPadding(dp(12), dp(8), dp(12), dp(8)); background = bg(fill, 0x00000000, 16)
        setOnClickListener { onClick() }
    }

    override fun onCreate() {
        super.onCreate()
        val vm = Bridge.vm
        if (vm == null || !Settings.canDrawOverlays(this)) { stopSelf(); return }
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val ctx = ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault)
        val white = Color.WHITE
        val dim = 0xB3FFFFFF.toInt()
        val accent = 0xFF7C9BFF.toInt()

        val c = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = bg(0xF2101628.toInt(), 0x33FFFFFF, 20)
            setPadding(dp(12), dp(8), dp(12), dp(12))
        }
        card = c

        // Заголовок: перетаскивание, свернуть, закрыть
        val header = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val title = label(ctx, "Глаза ИИ", 14f, white, true).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        val min = label(ctx, "—", 18f, dim).apply { setPadding(dp(12), dp(4), dp(12), dp(4)) }
        val close = label(ctx, "✕", 16f, dim).apply { setPadding(dp(12), dp(4), dp(4), dp(4)) }
        header.addView(title); header.addView(min); header.addView(close)
        c.addView(header)

        body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        thumb = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER; visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(-1, dp(170)).apply { topMargin = dp(6) }
        }
        status = label(ctx, "Готов. Нажмите «Смотреть» или задайте вопрос.", 12f, accent).apply { setPadding(0, dp(6), 0, dp(4)) }
        seen = label(ctx, "", 13f, white)
        seenScroll = ScrollView(ctx).apply {
            addView(seen); layoutParams = LinearLayout.LayoutParams(-1, dp(120))
            background = bg(0x14FFFFFF, 0x26FFFFFF, 12); setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        confirmText = label(ctx, "", 12f, 0xFFFFD60A.toInt()).apply { typeface = Typeface.MONOSPACE }
        val confirmRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
        val deny = button(ctx, "Отказаться", 0x22FFFFFF, white) { answer(false) }
        val allow = button(ctx, "Выполнить", accent, 0xFF0B1020.toInt()) { answer(true) }
        deny.layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) }
        allow.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        confirmRow.addView(deny); confirmRow.addView(allow)
        confirmBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(dp(8), dp(8), dp(8), dp(8))
            background = bg(0x22FBBF24, 0x66FBBF24, 12)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
            addView(label(ctx, "Подтвердите действие ИИ", 12f, white, true)); addView(confirmText); addView(confirmRow)
        }

        val actions = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        val look = button(ctx, "Смотреть", accent, 0xFF0B1020.toInt()) { submit("Опиши, что сейчас на экране, и предложи, чем можешь помочь.") }
        val clear = button(ctx, "Очистить", 0x22FFFFFF, white) { seen.text = ""; thumb.visibility = View.GONE; vm.reset() }
        look.layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) }
        clear.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        actions.addView(look); actions.addView(clear)

        input = EditText(ctx).apply {
            hint = "Команда ИИ про экран…"; textSize = 14f; setTextColor(white); setHintTextColor(dim)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE; maxLines = 3
            background = bg(0x14FFFFFF, 0x26FFFFFF, 14); setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_DOWN) {
                    setWindowFocusable(true)
                    handler.postDelayed({
                        requestFocus()
                        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
                    }, 80)
                }
                false
            }
        }
        mic = button(ctx, "Голос", 0x22FFFFFF, white) { toggleMic() }
        val send = button(ctx, "➤", accent, 0xFF0B1020.toInt()) { submit(input.text.toString()) }
        mic.layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6) }
        send.layoutParams = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6) }
        val inputRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, 0)
            addView(input); addView(mic); addView(send)
        }

        body.addView(thumb); body.addView(status); body.addView(seenScroll); body.addView(confirmBox); body.addView(actions); body.addView(inputRow)
        c.addView(body)

        lp = WindowManager.LayoutParams(
            dp(316), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = dp(10); y = dp(110) }

        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f
        header.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { sx = lp.x; sy = lp.y; tx = ev.rawX; ty = ev.rawY; true }
                MotionEvent.ACTION_MOVE -> { lp.x = sx + (ev.rawX - tx).toInt(); lp.y = sy + (ev.rawY - ty).toInt(); wm.updateViewLayout(c, lp); true }
                else -> false
            }
        }
        min.setOnClickListener { body.visibility = if (body.visibility == View.VISIBLE) View.GONE else View.VISIBLE; wm.updateViewLayout(c, lp) }
        close.setOnClickListener { stopSelf() }

        voice = Voice(applicationContext, { on, part -> mic.text = if (on) "● ${part.takeLast(14)}" else "Голос" }) { txt ->
            input.setText(txt); submit(txt)
        }
        wm.addView(c, lp)
        Bridge.overlay = ::onEvent
        Bridge.overlayActive = true
    }

    private fun setWindowFocusable(on: Boolean) {
        val c = card ?: return
        lp.flags = if (on) lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() else lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        try { wm.updateViewLayout(c, lp) } catch (_: Exception) {}
    }

    private fun toggleMic() {
        val v = voice ?: return
        if (v.listening) { v.stop(); return }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Разрешите микрофон: откройте RootAI → Чат → микрофон", Toast.LENGTH_LONG).show(); return
        }
        v.start()
    }

    private fun answer(ok: Boolean) {
        confirmBox.visibility = View.GONE
        Bridge.vm?.answer(ok)
    }

    /** Скрываем окно на время снимка, чтобы ИИ не видел само окно. */
    private fun submit(text: String) {
        val t = text.trim()
        val vm = Bridge.vm ?: return
        if (t.isEmpty()) return
        if (vm.busy) { Toast.makeText(this, "ИИ ещё работает", Toast.LENGTH_SHORT).show(); return }
        input.setText("")
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
        setWindowFocusable(false)
        status.text = "Снимаю экран…"
        card?.alpha = 0f
        handler.postDelayed({ vm.send(t, screen = true) }, 220)
    }

    private fun append(t: String) {
        if (t.isBlank()) return
        val cur = seen.text.toString()
        val next = if (cur.isEmpty()) t else "$cur\n\n$t"
        seen.text = if (next.length > 6000) next.takeLast(6000) else next
        seenScroll.post { seenScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun showShot(b64: String) {
        try {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            val o = BitmapFactory.Options().apply { inSampleSize = 2 }
            val nb = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o) ?: return
            thumb.setImageBitmap(nb); thumb.visibility = View.VISIBLE
            bmp?.recycle(); bmp = nb
        } catch (_: Exception) {}
    }

    private fun onEvent(e: JSONObject) {
        when (e.optString("t")) {
            "stage" -> status.text = e.optString("text")
            "text" -> append(e.optString("text"))
            "screenshot" -> { card?.alpha = 1f; showShot(e.optString("b64")) }
            "tool" -> status.text = "${e.optString("name")}: ${e.optString("status")}"
            "confirm" -> { card?.alpha = 1f; confirmText.text = e.optString("summary"); confirmBox.visibility = View.VISIBLE }
            "error" -> { card?.alpha = 1f; status.text = "Ошибка"; append("Ошибка: " + e.optString("text")) }
            "done" -> { card?.alpha = 1f; status.text = "Готово" }
        }
    }

    override fun onDestroy() {
        Bridge.overlay = null
        Bridge.overlayActive = false
        voice?.release()
        card?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bmp?.recycle()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
