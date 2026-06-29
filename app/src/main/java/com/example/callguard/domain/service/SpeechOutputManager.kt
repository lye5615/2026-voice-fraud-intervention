package com.example.callguard.domain.service

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

class SpeechOutputManager(context: Context) : TextToSpeech.OnInitListener {
    private val tts = TextToSpeech(context.applicationContext, this)
    private val queued = ArrayDeque<Pair<String, String>>()
    @Volatile private var ready = false
    @Volatile var isSpeaking = false
        private set

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { isSpeaking = true }
            override fun onDone(utteranceId: String?) { isSpeaking = false }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { isSpeaking = false }
        })
    }

    override fun onInit(status: Int) {
        ready = status == TextToSpeech.SUCCESS && tts.setLanguage(Locale.KOREAN) >= 0
        if (!ready) {
            Log.e(TAG, "Korean TextToSpeech initialization failed: $status")
            return
        }
        while (queued.isNotEmpty()) {
            val (text, id) = queued.removeFirst()
            tts.speak(text, TextToSpeech.QUEUE_ADD, null, id)
        }
    }

    @Synchronized
    fun speak(text: String, utteranceId: String = "callguard-${System.nanoTime()}") {
        if (text.isBlank()) return
        if (ready) tts.speak(text, TextToSpeech.QUEUE_ADD, null, utteranceId)
        else queued.addLast(text to utteranceId)
    }

    fun shutdown() {
        isSpeaking = false
        queued.clear()
        tts.stop()
        tts.shutdown()
    }

    companion object { private const val TAG = "SpeechOutputManager" }
}
