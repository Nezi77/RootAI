package com.rootai

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

class Voice(
    private val ctx: Context,
    private val onListening: (Boolean, String) -> Unit = { _, _ -> },
    private val onText: (String) -> Unit
) {
    private var sr: SpeechRecognizer? = null
    var listening by mutableStateOf(false)
    var partial by mutableStateOf("")

    fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            Toast.makeText(ctx, "Распознавание речи недоступно на устройстве", Toast.LENGTH_LONG).show(); return
        }
        sr?.destroy()
        sr = SpeechRecognizer.createSpeechRecognizer(ctx)
        sr!!.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) { listening = true; partial = ""; onListening(true, "") }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(e: Int) { listening = false; onListening(false, "") }
            override fun onResults(r: Bundle?) {
                listening = false
                onListening(false, "")
                r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onText)
            }
            override fun onPartialResults(p: Bundle?) {
                partial = p?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: ""
                onListening(true, partial)
            }
            override fun onEvent(t: Int, p: Bundle?) {}
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        sr!!.startListening(i)
    }
    fun stop() { sr?.stopListening() }
    fun release() { sr?.destroy(); sr = null }
}
