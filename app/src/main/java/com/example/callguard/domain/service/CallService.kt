package com.example.callguard.domain.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.example.callguard.MainActivity
import com.example.callguard.R
import com.example.callguard.data.signaling.SignalingClient
import com.example.callguard.data.signaling.SignalingEvent
import com.example.callguard.data.signaling.WebSocketSignalingClient
import com.example.callguard.data.webrtc.WebRtcManager
import com.example.callguard.domain.interfaces.RiskLevel
import com.example.callguard.domain.interfaces.RiskScore
import com.example.callguard.domain.pipeline.AudioProcessingPipeline
import com.example.callguard.domain.pipeline.MockInterventionEngine
import com.example.callguard.domain.pipeline.MockScamDetector
import com.example.callguard.domain.pipeline.MockSpeechRecognizer
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.vosk.Model
import org.vosk.android.StorageService

/**
 * Foreground service to manage active call state and process audio.
 * Using LifecycleService to simplify Coroutine lifecycle bindings.
 */
class CallService : LifecycleService() {
    private val TAG = "CallService"
    private val NOTIFICATION_ID = 101
    private val CHANNEL_ID = "CallServiceChannel"

    private val binder = CallServiceBinder()

    // WebRTC & Audio Pipeline Core
    lateinit var webRtcManager: WebRtcManager
        private set
    lateinit var audioPipeline: AudioProcessingPipeline
        private set

    // Mock Engines exposed for testing
    lateinit var localSpeechRecognizer: MockSpeechRecognizer
    lateinit var remoteSpeechRecognizer: MockSpeechRecognizer
    lateinit var scamDetector: MockScamDetector

    // Expose flow states for UI observation
    private val _callState = MutableStateFlow(CallState.IDLE)
    val callState: StateFlow<CallState> = _callState

    private var signalingClient: SignalingClient? = null
    private var pendingOfferSdp: String? = null

    private val _interventionTriggered = MutableSharedFlow<RiskLevel>(extraBufferCapacity = 8)
    val interventionTriggered: SharedFlow<RiskLevel> = _interventionTriggered

    enum class CallState {
        IDLE, RINGING, CONNECTED, DISCONNECTED
    }

    inner class CallServiceBinder : Binder() {
        fun getService(): CallService = this@CallService
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "CallService Created")
        createNotificationChannel()

        // 1. Initialize Mock AI modules
        localSpeechRecognizer = MockSpeechRecognizer(this)
        remoteSpeechRecognizer = MockSpeechRecognizer(this)
        scamDetector = MockScamDetector()
        
        val mockIntervention = MockInterventionEngine { riskLevel ->
            Log.w(TAG, "Intervention triggered for risk level: $riskLevel")
            _interventionTriggered.tryEmit(riskLevel)

            // Automate intervention when scam is detected
            if (riskLevel == RiskLevel.SCAM) {
                // Perform automated mitigation: Mute remote audio to protect victim
                muteRemoteAudio(true)
            }
        }

        // 2. Connect pipeline
        audioPipeline = AudioProcessingPipeline(
            localSpeechRecognizer,
            remoteSpeechRecognizer,
            scamDetector,
            mockIntervention
        )

        // 3. Initialize WebRTC manager with pipeline inputs
        webRtcManager = WebRtcManager(
            context = applicationContext,
            localAudioCallback = { data, sampleRate, channels ->
                audioPipeline.onLocalAudioFrame(data, sampleRate, channels)
            },
            remoteAudioCallback = { data, sampleRate, channels ->
                audioPipeline.onRemoteAudioFrame(data, sampleRate, channels)
            }
        )

        // 4. Initialize Vosk Offline STT Model
        initVoskModel()

        // 5. Observe local STT transcripts and send to remote device via signaling
        lifecycleScope.launch {
            localSpeechRecognizer.transcript.collect { text ->
                Log.d(TAG, "Sending final transcript: $text")
                signalingClient?.sendTranscript(text, isFinal = true)
            }
        }

        lifecycleScope.launch {
            localSpeechRecognizer.partialTranscript.collect { text ->
                Log.d(TAG, "Sending partial transcript: $text")
                signalingClient?.sendTranscript(text, isFinal = false)
            }
        }
    }

    private fun initVoskModel() {
        Log.d(TAG, "Initializing Vosk Model from assets...")
        StorageService.unpack(this, "model-ko", "model",
            { model: Model ->
                Log.d(TAG, "Vosk Model loaded successfully")
                localSpeechRecognizer.setModel(model)
                remoteSpeechRecognizer.setModel(model)
            },
            { exception: Exception ->
                Log.e(TAG, "Failed to unpack Vosk model: ${exception.message}")
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        Log.d(TAG, "CallService onStartCommand")
        startForeground(NOTIFICATION_ID, buildForegroundNotification())
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        Log.d(TAG, "CallService Bound")
        return binder
    }

    /**
     * Triggers WebRTC local audio track generation and starts loopback connection negotiation.
     */
    fun startInAppCall() {
        _callState.value = CallState.RINGING
        webRtcManager.startLocalAudioCapture()
        
        // Simulating immediate answer negotiation via Loopback signaling
        webRtcManager.startLoopbackCall(
            onOfferCreated = { sdp ->
                Log.d(TAG, "SDP Offer created successfully: ${sdp.type}")
            },
            onAnswerCreated = { sdp ->
                Log.d(TAG, "SDP Answer created successfully: ${sdp.type}")
                _callState.value = CallState.CONNECTED
            }
        )
    }

    fun startP2PCall(ip: String, roomId: String) {
        val serverUri = "ws://$ip:8080"
        Log.d(TAG, "Starting P2P call with Signaling Server: $serverUri, Room: $roomId")
        _callState.value = CallState.RINGING

        signalingClient = WebSocketSignalingClient(serverUri, roomId).also { client ->
            client.connect()
            lifecycleScope.launch {
                client.events.collect { event ->
                    handleSignalingEvent(event)
                }
            }
        }

        webRtcManager.startLocalAudioCapture()

        webRtcManager.initiateP2PCall(
            onIceCandidate = { candidate ->
                signalingClient?.sendIceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp)
            },
            onOfferCreated = { sdp ->
                Log.d(TAG, "P2P SDP Offer created. Sending to signaling...")
                signalingClient?.sendOffer(sdp.description)
            }
        )
    }

    fun listenForIncomingCalls(ip: String, roomId: String) {
        val serverUri = "ws://$ip:8080"
        Log.d(TAG, "Listening for incoming calls on Room: $roomId")

        signalingClient = WebSocketSignalingClient(serverUri, roomId).also { client ->
            client.connect()
            lifecycleScope.launch {
                client.events.collect { event ->
                    handleSignalingEvent(event)
                }
            }
        }
    }

    fun acceptP2PCall() {
        val offerSdp = pendingOfferSdp ?: return
        Log.d(TAG, "Accepting incoming P2P call...")

        webRtcManager.startLocalAudioCapture()

        webRtcManager.acceptP2PCall(
            offerSdp = offerSdp,
            onIceCandidate = { candidate ->
                signalingClient?.sendIceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp)
            },
            onAnswerCreated = { sdp ->
                Log.d(TAG, "P2P SDP Answer created. Sending to signaling...")
                signalingClient?.sendAnswer(sdp.description)
                _callState.value = CallState.CONNECTED
            }
        )
    }

    private fun handleSignalingEvent(event: SignalingEvent) {
        when (event) {
            is SignalingEvent.OfferReceived -> {
                Log.d(TAG, "Signaling: OfferReceived")
                pendingOfferSdp = event.sdp
                _callState.value = CallState.RINGING
            }
            is SignalingEvent.AnswerReceived -> {
                Log.d(TAG, "Signaling: AnswerReceived")
                webRtcManager.handleAnswer(event.sdp)
                _callState.value = CallState.CONNECTED
            }
            is SignalingEvent.IceCandidateReceived -> {
                Log.d(TAG, "Signaling: IceCandidateReceived")
                webRtcManager.handleIceCandidate(event.sdpMid, event.sdpMLineIndex, event.sdp)
            }
            is SignalingEvent.TranscriptReceived -> {
                Log.d(TAG, "Signaling: TranscriptReceived -> ${event.text} (isFinal=${event.isFinal})")
                remoteSpeechRecognizer.injectPhrase(event.text, event.isFinal)
            }
            is SignalingEvent.CallEnded -> {
                Log.d(TAG, "Signaling: CallEnded")
                hangUpCall()
            }
        }
    }

    /**
     * Mute local microphone input.
     */
    fun muteLocalMic(mute: Boolean) {
        webRtcManager.setLocalAudioMuted(mute)
    }

    /**
     * Mute incoming remote participant audio (intervention action).
     */
    fun muteRemoteAudio(mute: Boolean) {
        webRtcManager.setRemoteAudioMuted(mute)
    }

    /**
     * Ends call session and shuts down WebRTC and Pipelines.
     */
    fun hangUpCall() {
        Log.d(TAG, "Hanging up active call")
        _callState.value = CallState.DISCONNECTED
        
        signalingClient?.sendCallEnd()
        signalingClient?.disconnect()
        signalingClient = null
        pendingOfferSdp = null

        webRtcManager.stopCall()
        audioPipeline.reset()
        _callState.value = CallState.IDLE
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val serviceChannel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.call_notification_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(serviceChannel)
        }
    }

    private fun buildForegroundNotification(): Notification {
        val notificationIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, notificationIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.call_notification_title))
            .setContentText(getString(R.string.call_notification_desc))
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentIntent(pendingIntent)
            .build()
    }

    override fun onDestroy() {
        Log.d(TAG, "CallService Destroyed")
        hangUpCall()
        super.onDestroy()
    }
}
