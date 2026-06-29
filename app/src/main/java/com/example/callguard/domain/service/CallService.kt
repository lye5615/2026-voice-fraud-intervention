package com.example.callguard.domain.service

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.*
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.example.callguard.MainActivity
import com.example.callguard.R
import com.example.callguard.data.signaling.*
import com.example.callguard.data.webrtc.WebRtcManager
import com.example.callguard.data.webrtc.ControlEvent
import com.example.callguard.data.webrtc.ControlSendResult
import com.example.callguard.domain.config.DetectionConfig
import com.example.callguard.domain.config.WarningGate
import com.example.callguard.domain.interfaces.RiskLevel
import com.example.callguard.domain.interfaces.RiskScore
import com.example.callguard.domain.interfaces.SttStatus
import com.example.callguard.domain.model.ConversationMessage
import com.example.callguard.domain.model.MessageSource
import com.example.callguard.domain.model.SpeakerLabel
import com.example.callguard.domain.pipeline.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection

class CallService : LifecycleService() {
    enum class CallState { IDLE, RINGING, CONNECTED, DISCONNECTED, ERROR }
    enum class CallMode { LOOPBACK, LAN }
    data class WarningState(val visible: Boolean = false, val detectedCount: Int = 0, val eventId: Long = 0)

    inner class CallServiceBinder : Binder() { fun getService(): CallService = this@CallService }
    private val binder = CallServiceBinder()
    private val _callState = MutableStateFlow(CallState.IDLE)
    val callState: StateFlow<CallState> = _callState.asStateFlow()
    private val _connectionStatus = MutableStateFlow("통화 대기")
    val connectionStatus: StateFlow<String> = _connectionStatus.asStateFlow()
    private val _riskScore = MutableStateFlow(RiskScore(0f, RiskLevel.SAFE, emptyList()))
    val riskScore: StateFlow<RiskScore> = _riskScore.asStateFlow()
    private val _warningState = MutableStateFlow(WarningState())
    val warningState: StateFlow<WarningState> = _warningState.asStateFlow()

    lateinit var audioPipeline: AudioProcessingPipeline
        private set
    lateinit var localSpeechRecognizer: MockSpeechRecognizer
        private set
    lateinit var remoteSpeechRecognizer: MockSpeechRecognizer
        private set
    private lateinit var modelProvider: VoskModelProvider
    val sttStatus: StateFlow<SttStatus> get() = modelProvider.status

    private lateinit var webRtcManager: WebRtcManager
    private var signalingClient: SignalingClient? = null
    private lateinit var speechOutput: SpeechOutputManager
    private var signalingJob: Job? = null
    private var timeoutJob: Job? = null
    private var mode = CallMode.LOOPBACK
    private var role: SignalingRole? = null
    private var closing = false
    private val warningGate = WarningGate()
    private var warningSequence = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        modelProvider = VoskModelProvider(this)
        localSpeechRecognizer = MockSpeechRecognizer(modelProvider)
        remoteSpeechRecognizer = MockSpeechRecognizer(modelProvider)
        val detector = MockScamDetector()
        audioPipeline = AudioProcessingPipeline(localSpeechRecognizer, remoteSpeechRecognizer, detector)
        speechOutput = SpeechOutputManager(this)
        webRtcManager = WebRtcManager(
            context = applicationContext,
            localAudioCallback = { data, sampleRate, channels ->
                // Do not let locally generated TTS return as a duplicate microphone STT message.
                if (!speechOutput.isSpeaking) audioPipeline.onLocalAudioFrame(data, sampleRate, channels)
            },
            onLocalIceCandidate = { candidate ->
                signalingClient?.sendIceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp)
            },
            onConnectionState = ::onPeerConnectionState,
            onRemoteSpeech = { message ->
                audioPipeline.submitRemoteMessage(
                    message.id, message.text, message.timestamp, message.isTestMessage
                )
            },
            onRemoteKeywords = { audioPipeline.analyzeRemoteKeywordText(it) },
            onFraudAlertTriggered = { message ->
                audioPipeline.addSystemMessage("상대방이 보이스피싱 위험을 감지했습니다. 안내 음성을 재생합니다.")
                speechOutput.speak(message, "fraud-alert-${System.nanoTime()}")
            }
        )
        lifecycleScope.launch {
            audioPipeline.riskScoreFlow.collect { assessment ->
                _riskScore.value = assessment
                maybeTriggerWarning(assessment)
            }
        }
        lifecycleScope.launch {
            audioPipeline.messageFlow.collect { message ->
                if (mode == CallMode.LAN && message.source == MessageSource.LOCAL && message.isFinal) {
                    if (webRtcManager.sendSpeechMessage(message) == ControlSendResult.FAILED) {
                        audioPipeline.addSystemMessage("메시지를 보내지 못했습니다. DataChannel 연결을 확인하세요.")
                    }
                }
            }
        }
        lifecycleScope.launch {
            audioPipeline.keywordHitFlow.collect { (source, text) ->
                if (mode == CallMode.LAN && source == MessageSource.LOCAL) {
                    webRtcManager.sendKeywordHint(text)
                }
            }
        }
        Log.i(TAG, "Call service initialized")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        startForeground(NOTIFICATION_ID, buildForegroundNotification())
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    fun startLoopbackCall() {
        prepareNewCall(CallMode.LOOPBACK)
        _connectionStatus.value = "루프백 연결 협상 중"
        webRtcManager.startLoopbackCall(
            onOfferCreated = { Log.d(TAG, "Loopback offer created") },
            onAnswerCreated = {
                _callState.value = CallState.CONNECTED
                _connectionStatus.value = "루프백 연결됨"
            }
        )
    }

    fun startLanCall(serverUrl: String, roomId: String) {
        prepareNewCall(CallMode.LAN)
        _connectionStatus.value = "signaling server 연결 중"
        signalingClient = WebSocketSignalingClient().also { client ->
            signalingJob = lifecycleScope.launch { client.events.collect(::handleSignalingEvent) }
            client.connect(serverUrl, roomId)
        }
        timeoutJob = lifecycleScope.launch {
            delay(DetectionConfig.SIGNALING_TIMEOUT_MS)
            if (_callState.value != CallState.CONNECTED) failCall("연결 시간 초과: 서버 주소와 방 ID를 확인하세요.")
        }
    }

    private fun prepareNewCall(callMode: CallMode) {
        if (_callState.value != CallState.IDLE && _callState.value != CallState.ERROR) cleanupSession(false)
        mode = callMode
        role = null
        closing = false
        warningGate.reset()
        _warningState.value = WarningState()
        audioPipeline.reset()
        webRtcManager.startLocalAudioCapture()
        _callState.value = CallState.RINGING
    }

    private fun handleSignalingEvent(event: SignalingEvent) {
        when (event) {
            is SignalingEvent.RoomJoined -> {
                role = event.role
                webRtcManager.preparePeerConnection(event.role == SignalingRole.CALLER)
                _connectionStatus.value = if (event.peerCount == 1) "방 생성됨 · 상대방 대기 중" else "상대방 입장 · 연결 준비 중"
            }
            SignalingEvent.PeerReady -> if (role == SignalingRole.CALLER) {
                _connectionStatus.value = "WebRTC offer 생성 중"
                webRtcManager.createOffer(
                    onCreated = { signalingClient?.sendOffer(it.description) },
                    onError = ::failCall
                )
            }
            is SignalingEvent.OfferReceived -> webRtcManager.receiveOffer(
                event.sdp,
                onAnswer = { signalingClient?.sendAnswer(it.description) },
                onError = ::failCall
            )
            is SignalingEvent.AnswerReceived -> webRtcManager.receiveAnswer(
                event.sdp,
                onSuccess = { _connectionStatus.value = "원격 SDP 설정 완료" },
                onError = ::failCall
            )
            is SignalingEvent.IceCandidateReceived -> webRtcManager.addRemoteIceCandidate(
                IceCandidate(event.sdpMid, event.sdpMLineIndex, event.sdp)
            )
            SignalingEvent.CallEnded -> endFromRemote("상대방이 통화를 종료했습니다.")
            SignalingEvent.PeerLeft -> endFromRemote("상대방이 방을 나갔습니다.")
            is SignalingEvent.Error -> failCall(event.message)
        }
    }

    private fun onPeerConnectionState(state: PeerConnection.PeerConnectionState) {
        when (state) {
            PeerConnection.PeerConnectionState.CONNECTED -> {
                timeoutJob?.cancel()
                _callState.value = CallState.CONNECTED
                _connectionStatus.value = "WebRTC 음성 통화 연결됨"
            }
            PeerConnection.PeerConnectionState.FAILED -> failCall("WebRTC 연결 실패")
            PeerConnection.PeerConnectionState.DISCONNECTED -> _connectionStatus.value = "네트워크 연결이 일시 중단됨"
            PeerConnection.PeerConnectionState.CLOSED -> if (!closing) _connectionStatus.value = "WebRTC 연결 종료"
            else -> _connectionStatus.value = "WebRTC: $state"
        }
    }

    private fun maybeTriggerWarning(risk: RiskScore) {
        if (!warningGate.onRiskCount(risk.uniqueCount)) return
        warningSequence++
        _warningState.value = WarningState(true, risk.uniqueCount, warningSequence)
        audioPipeline.addSystemMessage("보이스피싱 위험 감지: 의심 키워드 ${risk.uniqueCount}개")
        vibrateTwice()
        if (mode == CallMode.LAN) webRtcManager.sendFraudAlert(DetectionConfig.WARNING_MESSAGE)
        Log.w(TAG, "Voice phishing warning #$warningSequence, unique keywords=${risk.uniqueCount}")
    }

    fun dismissWarning() {
        warningGate.dismiss(_riskScore.value.uniqueCount)
        _warningState.value = _warningState.value.copy(visible = false)
    }

    fun sendTestSpeech(text: String) {
        if (text.isBlank()) return
        val normalized = text.trim()
        val message = ConversationMessage(
            text = normalized,
            speakerLabel = SpeakerLabel.ME,
            source = MessageSource.LOCAL,
            isTestMessage = true
        )
        audioPipeline.submitLocalTestMessage(message)
        val localKeywords = DetectionConfig.findCanonicalKeywords(normalized)
        if (localKeywords.isNotEmpty()) {
            audioPipeline.addSystemMessage("내 테스트 발화에서 의심 키워드 검출: ${localKeywords.joinToString()}")
        }
        speechOutput.speak(normalized, "test-${message.id}")
    }

    fun muteLocalMic(mute: Boolean) = webRtcManager.setLocalAudioMuted(mute)
    fun muteRemoteAudio(mute: Boolean) = webRtcManager.setRemoteAudioMuted(mute)

    fun hangUpCall() {
        if (closing) return
        closing = true
        if (mode == CallMode.LAN) signalingClient?.sendCallEnd()
        _connectionStatus.value = "통화 종료됨"
        _callState.value = CallState.DISCONNECTED
        cleanupSession(true)
    }

    private fun endFromRemote(message: String) {
        if (closing) return
        closing = true
        _connectionStatus.value = message
        _callState.value = CallState.DISCONNECTED
        cleanupSession(false)
    }

    private fun failCall(message: String) {
        if (closing) return
        Log.e(TAG, message)
        closing = true
        _connectionStatus.value = message
        _callState.value = CallState.ERROR
        cleanupSession(false, keepError = true)
    }

    private fun cleanupSession(stop: Boolean, keepError: Boolean = false) {
        timeoutJob?.cancel()
        signalingJob?.cancel()
        signalingClient?.disconnect()
        signalingClient = null
        webRtcManager.stopCall()
        audioPipeline.reset()
        role = null
        _warningState.value = WarningState()
        if (!keepError) _callState.value = CallState.IDLE
        if (stop) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrateTwice() {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java).defaultVibrator
        } else getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        if (!vibrator.hasVibrator()) return
        vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 300, 180, 300), -1))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.call_notification_channel), NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildForegroundNotification(): Notification {
        val pending = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.call_notification_title))
            .setContentText(getString(R.string.call_notification_desc))
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentIntent(pending).setOngoing(true).build()
    }

    override fun onDestroy() {
        closing = true
        timeoutJob?.cancel()
        signalingJob?.cancel()
        signalingClient?.disconnect()
        webRtcManager.dispose()
        localSpeechRecognizer.close()
        remoteSpeechRecognizer.close()
        modelProvider.close()
        speechOutput.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CallService"
        private const val NOTIFICATION_ID = 101
        private const val CHANNEL_ID = "CallServiceChannel"
    }
}
