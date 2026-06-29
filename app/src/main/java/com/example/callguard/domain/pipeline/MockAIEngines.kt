package com.example.callguard.domain.pipeline

import android.content.Context
import android.util.Log
import com.example.callguard.domain.config.DetectionConfig
import com.example.callguard.domain.interfaces.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService

/** Loads the large asset exactly once and shares the Model between recognizers. */
class VoskModelProvider(context: Context) {
    private val _status = MutableStateFlow(SttStatus.LOADING)
    val status: StateFlow<SttStatus> = _status.asStateFlow()

    @Volatile
    var model: Model? = null
        private set

    init {
        StorageService.unpack(context, "model-ko", "model",
            { loaded ->
                model = loaded
                _status.value = SttStatus.READY
                Log.i(TAG, "Vosk Korean model loaded")
            },
            { error ->
                val missing = error.message?.contains("model-ko", ignoreCase = true) == true
                _status.value = if (missing) SttStatus.MODEL_MISSING else SttStatus.ERROR
                Log.e(TAG, "Vosk model unavailable. Run scripts/setup-vosk-model.sh", error)
            }
        )
    }

    fun close() {
        model?.close()
        model = null
    }

    companion object { private const val TAG = "VoskModelProvider" }
}

class MockSpeechRecognizer(private val provider: VoskModelProvider) : SpeechRecognizer {
    private val scope = CoroutineScope(Dispatchers.Default)
    private val _transcript = MutableSharedFlow<String>(extraBufferCapacity = 64)
    override val transcript: SharedFlow<String> = _transcript
    private val _partial = MutableSharedFlow<String>(extraBufferCapacity = 64)
    override val partialTranscript: SharedFlow<String> = _partial
    private val _keywords = MutableSharedFlow<String>(extraBufferCapacity = 64)
    override val keywordTranscript: SharedFlow<String> = _keywords
    override val status: StateFlow<SttStatus> = provider.status

    private var generalRecognizer: Recognizer? = null
    private var keywordRecognizer: Recognizer? = null
    private var recognizerSampleRate = 0

    @Synchronized
    override fun feedAudio(pcmData: ByteArray, sampleRate: Int, channels: Int) {
        if (pcmData.isEmpty() || provider.model == null) return
        ensureRecognizers(sampleRate)
        generalRecognizer?.let { recognizer ->
            if (recognizer.acceptWaveForm(pcmData, pcmData.size)) {
                emitJson(recognizer.result, "text", _transcript)
            } else {
                emitJson(recognizer.partialResult, "partial", _partial)
            }
        }
        keywordRecognizer?.let { recognizer ->
            if (recognizer.acceptWaveForm(pcmData, pcmData.size)) {
                emitJson(recognizer.result, "text", _keywords)
            }
        }
    }

    private fun ensureRecognizers(sampleRate: Int) {
        if (generalRecognizer != null && recognizerSampleRate == sampleRate) return
        generalRecognizer?.close()
        keywordRecognizer?.close()
        val model = provider.model ?: return
        try {
            generalRecognizer = Recognizer(model, sampleRate.toFloat())
            keywordRecognizer = Recognizer(model, sampleRate.toFloat(), DetectionConfig.voskGrammar)
            recognizerSampleRate = sampleRate
            Log.i(TAG, "General and keyword Vosk recognizers ready at ${sampleRate}Hz")
        } catch (error: Exception) {
            Log.e(TAG, "Recognizer initialization failed", error)
        }
    }

    private fun emitJson(json: String, key: String, flow: MutableSharedFlow<String>) {
        val text = Regex("\"$key\"\\s*:\\s*\"([^\"]*)\"").find(json)?.groupValues?.get(1).orEmpty()
        if (text.isNotBlank()) scope.launch { flow.emit(text) }
    }

    fun injectPhrase(phrase: String) {
        if (phrase.isNotBlank()) scope.launch { _transcript.emit(phrase.trim()) }
    }

    @Synchronized
    override fun reset() {
        generalRecognizer?.reset()
        keywordRecognizer?.reset()
    }

    fun close() {
        generalRecognizer?.close()
        keywordRecognizer?.close()
        generalRecognizer = null
        keywordRecognizer = null
    }

    companion object { private const val TAG = "VoskRecognizer" }
}

class MockScamDetector : ScamDetector {
    private val scope = CoroutineScope(Dispatchers.Default)
    private val _riskState = MutableSharedFlow<RiskScore>(replay = 1, extraBufferCapacity = 16)
    override val riskState: SharedFlow<RiskScore> = _riskState
    private val matchedKeywords = linkedSetOf<String>()

    init { emitCurrent() }

    @Synchronized
    override fun analyzeText(text: String) {
        val changed = matchedKeywords.addAll(DetectionConfig.findCanonicalKeywords(text))
        if (changed) emitCurrent()
    }

    @Synchronized
    private fun emitCurrent() {
        val count = matchedKeywords.size
        val level = when {
            count >= DetectionConfig.FIRST_WARNING_UNIQUE_COUNT -> RiskLevel.SCAM
            count > 0 -> RiskLevel.SUSPICIOUS
            else -> RiskLevel.SAFE
        }
        val score = RiskScore(
            probability = (count.toFloat() / DetectionConfig.FIRST_WARNING_UNIQUE_COUNT).coerceIn(0f, 1f),
            level = level,
            matchedKeywords = matchedKeywords.toList(),
            uniqueCount = count,
            warningThreshold = DetectionConfig.FIRST_WARNING_UNIQUE_COUNT
        )
        scope.launch { _riskState.emit(score) }
    }

    @Synchronized
    override fun reset() {
        matchedKeywords.clear()
        emitCurrent()
    }
}

class MockInterventionEngine(private val onInterventionTriggered: (RiskLevel) -> Unit) : InterventionEngine {
    override fun executeIntervention(level: RiskLevel) = onInterventionTriggered(level)
    override fun reset() = Unit
}
