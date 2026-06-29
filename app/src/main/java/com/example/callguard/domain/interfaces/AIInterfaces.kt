package com.example.callguard.domain.interfaces

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Representing the risk category of the active call.
 */
enum class RiskLevel {
    SAFE,      // Normal call
    SUSPICIOUS,// Minor keywords detected
    SCAM       // Definite voice phishing indicators
}

/**
 * Model structure for the result of scam analysis.
 */
data class RiskScore(
    val probability: Float,
    val level: RiskLevel,
    val matchedKeywords: List<String>,
    val uniqueCount: Int = matchedKeywords.size,
    val warningThreshold: Int = 3
)

enum class SttStatus { LOADING, READY, MODEL_MISSING, ERROR }

/**
 * SpeechRecognizer defines the interface to convert raw audio streams into text.
 */
interface SpeechRecognizer {
    val transcript: SharedFlow<String>
    val partialTranscript: SharedFlow<String>
    val keywordTranscript: SharedFlow<String>
    val status: StateFlow<SttStatus>
    fun feedAudio(pcmData: ByteArray, sampleRate: Int, channels: Int)
    fun reset()
}

/**
 * ScamDetector analyzes text transcripts to assess risk.
 */
interface ScamDetector {
    val riskState: SharedFlow<RiskScore>
    fun analyzeText(text: String)
    fun reset()
}

/**
 * InterventionEngine coordinates UI overlays, mutes, or call terminations based on risk.
 */
interface InterventionEngine {
    fun executeIntervention(level: RiskLevel)
    fun reset()
}
