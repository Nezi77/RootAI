package com.rootai

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

object Providers {
    val ids = listOf("openai", "polza", "gemini", "claude", "local")
    fun title(id: String) = when (id) { "openai" -> "OpenAI"; "polza" -> "Polza.ai"; "gemini" -> "Gemini"; "claude" -> "Claude"; else -> "Локальная" }
    fun defModel(id: String) = when (id) { "openai" -> "gpt-4o"; "gemini" -> "gemini-2.5-flash"; "claude" -> "claude-sonnet-4-5"; "polza" -> ""; else -> "llama3.1" }
    fun defBase(id: String) = when (id) { "openai" -> "https://api.openai.com/v1"; "polza" -> "https://api.polza.ai/api/v1"; "local" -> "http://127.0.0.1:11434/v1"; else -> "" }
}

/** Ключи — в EncryptedSharedPreferences (мастер-ключ в Android Keystore). Демон хранит ключ только в RAM. */
object Store {
    private lateinit var p: SharedPreferences
    fun init(c: Context) {
        val mk = MasterKey.Builder(c).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        p = EncryptedSharedPreferences.create(
            c, "secure", mk,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }
    var provider: String
        get() = p.getString("provider", "claude")!!
        set(v) { p.edit().putString("provider", v).apply() }
    var sanitize: Boolean
        get() = p.getBoolean("sanitize", true)
        set(v) { p.edit().putBoolean("sanitize", v).apply() }
    var voiceMode: Boolean
        get() = p.getBoolean("voiceMode", false)
        set(v) { p.edit().putBoolean("voiceMode", v).apply() }
    /** Был ли root выдан раньше (только для текста на экране проверки). */
    var rootGranted: Boolean
        get() = p.getBoolean("rootGranted", false)
        set(v) { p.edit().putBoolean("rootGranted", v).apply() }
    /** 0 = авто, 1 = всегда Lite, 2 = полный режим */
    var liteMode: Int
        get() = p.getInt("liteMode", 0)
        set(v) { p.edit().putInt("liteMode", v).apply() }

    fun key(pr: String) = p.getString("key_$pr", "")!!
    fun model(pr: String) = p.getString("model_$pr", null) ?: Providers.defModel(pr)
    fun base(pr: String) = p.getString("base_$pr", null) ?: Providers.defBase(pr)
    fun save(pr: String, key: String, model: String, base: String) {
        p.edit().putString("key_$pr", key.trim()).putString("model_$pr", model.trim())
            .putString("base_$pr", base.trim().ifEmpty { Providers.defBase(pr) }).apply()
    }
}
