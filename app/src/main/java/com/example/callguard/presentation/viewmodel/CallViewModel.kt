package com.example.callguard.presentation.viewmodel

import android.content.*
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.callguard.domain.config.DetectionConfig
import com.example.callguard.domain.interfaces.*
import com.example.callguard.domain.service.CallService
import com.example.callguard.domain.model.ConversationMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class CallViewModel : ViewModel() {
    private var callService: CallService? = null
    private var isServiceBound = false
    private var serviceCollectors: Job? = null
    private val _callState = MutableStateFlow(CallService.CallState.IDLE)
    val callState = _callState.asStateFlow()
    private val _connectionStatus = MutableStateFlow("통화 대기")
    val connectionStatus = _connectionStatus.asStateFlow()
    private val _sttStatus = MutableStateFlow(SttStatus.LOADING)
    val sttStatus = _sttStatus.asStateFlow()
    private val _transcripts = MutableStateFlow<List<ConversationMessage>>(emptyList())
    val transcripts = _transcripts.asStateFlow()
    private val _riskScore = MutableStateFlow(RiskScore(0f, RiskLevel.SAFE, emptyList()))
    val riskScore = _riskScore.asStateFlow()
    private val _warningState = MutableStateFlow(CallService.WarningState())
    val warningState = _warningState.asStateFlow()
    val showWarningOverlay = warningState.map { it.visible }.stateIn(
        viewModelScope, SharingStarted.Eagerly, false
    )
    private val _isLocalMuted = MutableStateFlow(false)
    val isLocalMuted = _isLocalMuted.asStateFlow()
    private val _isRemoteMuted = MutableStateFlow(false)
    val isRemoteMuted = _isRemoteMuted.asStateFlow()

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            callService = (binder as CallService.CallServiceBinder).getService()
            isServiceBound = true
            collectService(callService ?: return)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceCollectors?.cancel()
            callService = null
            isServiceBound = false
        }
    }

    private fun collectService(service: CallService) {
        serviceCollectors?.cancel()
        serviceCollectors = viewModelScope.launch {
            launch { service.callState.collect { _callState.value = it } }
            launch { service.connectionStatus.collect { _connectionStatus.value = it } }
            launch { service.sttStatus.collect { _sttStatus.value = it } }
            launch { service.riskScore.collect { _riskScore.value = it } }
            launch { service.warningState.collect { _warningState.value = it } }
            launch { service.audioPipeline.messageFlow.collect(::updateTranscript) }
        }
    }

    fun bindCallService(context: Context) {
        if (isServiceBound) return
        context.bindService(Intent(context, CallService::class.java), serviceConnection, Context.BIND_AUTO_CREATE)
    }

    fun unbindCallService(context: Context) {
        if (!isServiceBound) return
        serviceCollectors?.cancel()
        context.unbindService(serviceConnection)
        isServiceBound = false
        callService = null
    }

    fun startLanCall(context: Context, serverInput: String, roomId: String) {
        val url = normalizeServerUrl(serverInput)
        startAndRun(context) { it.startLanCall(url, roomId.trim()) }
    }

    fun startLoopbackCall(context: Context) = startAndRun(context) { it.startLoopbackCall() }

    private fun startAndRun(context: Context, action: (CallService) -> Unit) {
        ContextCompat.startForegroundService(context, Intent(context, CallService::class.java))
        viewModelScope.launch {
            if (!isServiceBound) bindCallService(context)
            repeat(30) {
                callService?.let { service -> action(service); return@launch }
                delay(100)
            }
            _connectionStatus.value = "통화 서비스 연결 시간 초과"
            _callState.value = CallService.CallState.ERROR
        }
    }

    fun normalizeServerUrl(input: String): String {
        var value = input.trim().removeSuffix("/")
        if (!value.startsWith("ws://") && !value.startsWith("wss://")) value = "ws://$value"
        val hostPart = value.substringAfter("://")
        if (!hostPart.contains(":")) value += ":${DetectionConfig.SIGNALING_PORT}"
        return value
    }

    fun endCall() { callService?.hangUpCall(); resetUi() }
    fun dismissOverlay() = callService?.dismissWarning() ?: Unit
    fun sendTestSpeech(text: String) = callService?.sendTestSpeech(text) ?: Unit
    fun simulateRemoteSpeech(phrase: String) = sendTestSpeech(phrase)

    fun toggleLocalMute() {
        _isLocalMuted.value = !_isLocalMuted.value
        callService?.muteLocalMic(_isLocalMuted.value)
    }

    fun toggleRemoteMute() {
        _isRemoteMuted.value = !_isRemoteMuted.value
        callService?.muteRemoteAudio(_isRemoteMuted.value)
    }

    private fun updateTranscript(message: ConversationMessage) {
        if (message.text.isBlank()) return
        val list = _transcripts.value.toMutableList()
        val existingIndex = list.indexOfFirst { it.id == message.id }
        if (existingIndex >= 0) list[existingIndex] = message else list.add(message)
        _transcripts.value = list.takeLast(100)
    }

    private fun resetUi() {
        _transcripts.value = emptyList()
        _riskScore.value = RiskScore(0f, RiskLevel.SAFE, emptyList())
        _warningState.value = CallService.WarningState()
        _isLocalMuted.value = false
        _isRemoteMuted.value = false
    }

    override fun onCleared() {
        serviceCollectors?.cancel()
        Log.d(TAG, "ViewModel cleared")
        super.onCleared()
    }

    companion object { private const val TAG = "CallViewModel" }
}
