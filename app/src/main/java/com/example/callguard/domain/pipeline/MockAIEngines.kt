package com.example.callguard.domain.pipeline

import android.content.Context
import android.util.Log
import com.example.callguard.domain.interfaces.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService
import kotlin.math.sqrt

/**
 * MockSpeechRecognizer performs actual offline STT transcription using Vosk.
 * Accepts a shared model reference to avoid concurrent unpacking and memory bloat.
 */
class MockSpeechRecognizer(private val context: Context) : SpeechRecognizer {
    private val TAG = "MockSpeechRecognizer"
    private val scope = CoroutineScope(Dispatchers.Default)

    private val _transcript = MutableSharedFlow<String>(extraBufferCapacity = 64)
    override val transcript: SharedFlow<String> = _transcript

    private val _partialTranscript = MutableSharedFlow<String>(extraBufferCapacity = 64)
    override val partialTranscript: SharedFlow<String> = _partialTranscript

    private var isSpeaking = false
    
    // Vosk Model & Recognizer (shared model assigned from service)
    private var model: Model? = null
    private var recognizer: Recognizer? = null

    /**
     * Sets the shared Vosk model once it has been unpacked.
     */
    fun setModel(m: Model) {
        this.model = m
        Log.d(TAG, "Shared Vosk model set for recognizer")
    }

    override fun feedAudio(pcmData: ByteArray, sampleRate: Int, channels: Int) {
        val currentModel = model
        if (currentModel == null) {
            // Calculate RMS energy even if model is not loaded to trace voice activity
            calculateEnergy(pcmData)
            return
        }

        // Initialize recognizer dynamically with the stream's sample rate
        if (recognizer == null) {
            try {
                recognizer = Recognizer(currentModel, sampleRate.toFloat())
                Log.d(TAG, "Vosk Recognizer initialized at $sampleRate Hz")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to create Vosk Recognizer: ${e.message}")
                return
            }
        }

        val rec = recognizer ?: return

        // Downmix stereo to mono if WebRTC captures 2 channels (Vosk requires mono)
        val monoPcm = if (channels > 1) {
            convertStereoToMono(pcmData)
        } else {
            pcmData
        }
        
        // Feed raw PCM audio frames to Vosk engine
        if (rec.acceptWaveForm(monoPcm, monoPcm.size)) {
            val resultJson = rec.result
            val text = parseVoskJson(resultJson, "text")
            if (text.isNotBlank()) {
                Log.d(TAG, "Speech Transcribed (Final): $text")
                scope.launch {
                    _transcript.emit(text)
                }
            }
        } else {
            val partialJson = rec.partialResult
            val partialText = parseVoskJson(partialJson, "partial")
            if (partialText.isNotBlank()) {
                scope.launch {
                    _partialTranscript.emit(partialText)
                }
            }
        }
    }

    private fun convertStereoToMono(stereoData: ByteArray): ByteArray {
        val monoData = ByteArray(stereoData.size / 2)
        var monoIndex = 0
        for (i in 0 until stereoData.size step 4) {
            if (i + 1 < stereoData.size && monoIndex + 1 < monoData.size) {
                // Keep the left channel sample (first 2 bytes of the 16-bit stereo frame)
                monoData[monoIndex] = stereoData[i]
                monoData[monoIndex + 1] = stereoData[i + 1]
                monoIndex += 2
            }
        }
        return monoData
    }

    private fun calculateEnergy(pcmData: ByteArray) {
        var sum = 0.0
        for (i in 0 until pcmData.size step 2) {
            if (i + 1 < pcmData.size) {
                val sample = ((pcmData[i + 1].toInt() shl 8) or (pcmData[i].toInt() and 0xFF)).toDouble()
                sum += sample * sample
            }
        }
        val rms = sqrt(sum / (pcmData.size / 2))
        val voiceThreshold = 500.0
        if (rms > voiceThreshold) {
            if (!isSpeaking) {
                isSpeaking = true
                Log.d(TAG, "Mic Activity detected (RMS: $rms) [STT Model Unpacking...]")
            }
        } else {
            if (isSpeaking) {
                isSpeaking = false
            }
        }
    }

    private fun parseVoskJson(json: String, key: String): String {
        val regex = """"$key"\s*:\s*"([^"]*)"""".toRegex()
        val match = regex.find(json)
        return match?.groups?.get(1)?.value ?: ""
    }

    /**
     * Allows UI or testing to directly inject a phishing script line.
     */
    fun injectPhrase(phrase: String, isFinal: Boolean = true) {
        scope.launch {
            if (isFinal) {
                _transcript.emit(phrase)
            } else {
                _partialTranscript.emit(phrase)
            }
        }
    }

    override fun reset() {
        recognizer?.reset()
        isSpeaking = false
    }
}

/**
 * MockScamDetector performs simple keyword matching to simulate NLP analysis.
 */
class MockScamDetector : ScamDetector {
    private val TAG = "MockScamDetector"
    private val scope = CoroutineScope(Dispatchers.Default)

    private val _riskState = MutableSharedFlow<RiskScore>(extraBufferCapacity = 64)
    override val riskState: SharedFlow<RiskScore> = _riskState

    private val matchedKeywords = mutableSetOf<String>()

    private val phishingKeywords = listOf(
        "검사", "검찰", "대포통장", "송금", "비밀번호", "주민등록번호", "안전 계좌", "수사", "수사관"
    )

    override fun analyzeText(text: String) {
        var newlyMatched = false

        // Match keywords
        for (keyword in phishingKeywords) {
            if (text.contains(keyword) && !matchedKeywords.contains(keyword)) {
                matchedKeywords.add(keyword)
                newlyMatched = true
            }
        }

        if (newlyMatched || matchedKeywords.isNotEmpty()) {
            val count = matchedKeywords.size
            val (prob, level) = when {
                count >= 4 -> 0.95f to RiskLevel.SCAM
                count >= 2 -> 0.65f to RiskLevel.SUSPICIOUS
                count >= 1 -> 0.35f to RiskLevel.SUSPICIOUS
                else -> 0.05f to RiskLevel.SAFE
            }

            scope.launch {
                val score = RiskScore(prob, level, matchedKeywords.toList())
                Log.d(TAG, "Risk score updated: $score")
                _riskState.emit(score)
            }
        }
    }

    override fun reset() {
        matchedKeywords.clear()
        scope.launch {
            _riskState.emit(RiskScore(0.0f, RiskLevel.SAFE, emptyList()))
        }
    }
}

/**
 * MockInterventionEngine logs actions and handles mock trigger notifications.
 */
class MockInterventionEngine(
    private val onInterventionTriggered: (RiskLevel) -> Unit
) : InterventionEngine {

    override fun executeIntervention(level: RiskLevel) {
        Log.d("MockInterventionEngine", "Executing intervention for level: $level")
        onInterventionTriggered(level)
    }

    override fun reset() {
        // No-op
    }
}
