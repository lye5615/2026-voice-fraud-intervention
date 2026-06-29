package com.example.callguard.domain.pipeline

import com.example.callguard.domain.interfaces.RiskScore
import com.example.callguard.domain.model.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

class AudioProcessingPipeline(
    val localSpeechRecognizer: MockSpeechRecognizer,
    val remoteSpeechRecognizer: MockSpeechRecognizer,
    val scamDetector: MockScamDetector
) {
    private val scope = CoroutineScope(Dispatchers.Default)
    private val _messages = MutableSharedFlow<ConversationMessage>(extraBufferCapacity = 128)
    val messageFlow: SharedFlow<ConversationMessage> = _messages
    private val _keywordHits = MutableSharedFlow<Pair<MessageSource, String>>(extraBufferCapacity = 64)
    val keywordHitFlow: SharedFlow<Pair<MessageSource, String>> = _keywordHits
    val riskScoreFlow: SharedFlow<RiskScore> = scamDetector.riskState
    private var localPartialId: String? = null
    private var remotePartialId: String? = null

    init {
        scope.launch { localSpeechRecognizer.transcript.collect { text ->
            val id = localPartialId ?: java.util.UUID.randomUUID().toString()
            localPartialId = null
            submit(ConversationMessage(id, text, SpeakerLabel.ME, MessageSource.LOCAL))
        } }
        scope.launch { remoteSpeechRecognizer.transcript.collect { text ->
            val id = remotePartialId ?: java.util.UUID.randomUUID().toString()
            remotePartialId = null
            submit(ConversationMessage(id, text, SpeakerLabel.REMOTE, MessageSource.REMOTE))
        } }
        scope.launch { localSpeechRecognizer.partialTranscript.collect { text ->
            val id = localPartialId ?: java.util.UUID.randomUUID().toString().also { localPartialId = it }
            submit(ConversationMessage(id, text, SpeakerLabel.ME, MessageSource.LOCAL, isFinal = false))
        } }
        scope.launch { remoteSpeechRecognizer.partialTranscript.collect { text ->
            val id = remotePartialId ?: java.util.UUID.randomUUID().toString().also { remotePartialId = it }
            submit(ConversationMessage(id, text, SpeakerLabel.REMOTE, MessageSource.REMOTE, isFinal = false))
        } }
        // Local keyword hits are sent to the peer but never affect this device's victim risk state.
        scope.launch { localSpeechRecognizer.keywordTranscript.collect { _keywordHits.emit(MessageSource.LOCAL to it) } }
        scope.launch { remoteSpeechRecognizer.keywordTranscript.collect {
            _keywordHits.emit(MessageSource.REMOTE to it)
            scamDetector.analyzeText(it)
        } }
    }

    private suspend fun submit(message: ConversationMessage) {
        _messages.emit(message)
        if (DetectionRoutingPolicy.shouldAnalyze(message)) scamDetector.analyzeText(message.text)
    }

    fun submitLocalTestMessage(message: ConversationMessage) {
        require(message.source == MessageSource.LOCAL)
        scope.launch { submit(message) }
    }

    fun submitRemoteMessage(id: String, text: String, timestamp: Long, isTestMessage: Boolean) {
        scope.launch {
            submit(ConversationMessage(id, text, SpeakerLabel.REMOTE, MessageSource.REMOTE, timestamp, isTestMessage))
        }
    }

    fun addSystemMessage(text: String) {
        scope.launch { submit(ConversationMessage(text = text, speakerLabel = SpeakerLabel.SYSTEM, source = MessageSource.SYSTEM)) }
    }

    fun analyzeRemoteKeywordText(text: String) = scamDetector.analyzeText(text)

    fun onLocalAudioFrame(data: ByteArray, sampleRate: Int, channels: Int) =
        localSpeechRecognizer.feedAudio(data, sampleRate, channels)

    fun onRemoteAudioFrame(data: ByteArray, sampleRate: Int, channels: Int) =
        remoteSpeechRecognizer.feedAudio(data, sampleRate, channels)

    fun reset() {
        localPartialId = null
        remotePartialId = null
        localSpeechRecognizer.reset()
        remoteSpeechRecognizer.reset()
        scamDetector.reset()
    }
}
