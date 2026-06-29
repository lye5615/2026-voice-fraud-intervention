package com.example.callguard.data.webrtc

import android.content.Context
import android.media.AudioManager
import android.util.Log
import com.example.callguard.domain.model.ConversationMessage
import org.webrtc.*
import org.webrtc.audio.AudioDeviceModule
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque

class WebRtcManager(
    private val context: Context,
    private val localAudioCallback: (ByteArray, Int, Int) -> Unit,
    private val onLocalIceCandidate: (IceCandidate) -> Unit,
    private val onConnectionState: (PeerConnection.PeerConnectionState) -> Unit,
    private val onRemoteSpeech: (ControlEvent.Speech) -> Unit,
    private val onRemoteKeywords: (String) -> Unit,
    private val onFraudAlertTriggered: (String) -> Unit
) {
    private var factory: PeerConnectionFactory? = null
    private var audioDeviceModule: AudioDeviceModule? = null
    private var peerConnection: PeerConnection? = null
    private var loopbackPeer: PeerConnection? = null
    private var localAudioTrack: AudioTrack? = null
    private var remoteAudioTrack: AudioTrack? = null
    private var localAudioSource: AudioSource? = null
    private var dataChannel: DataChannel? = null
    private val pendingRemoteCandidates = ArrayDeque<IceCandidate>()
    private val pendingControlMessages = ArrayDeque<String>()
    private var remoteDescriptionSet = false
    private var localMuted = false
    private var remoteMuted = false

    init { initializeFactory() }

    private fun initializeFactory() {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .setEnableInternalTracer(false).createInitializationOptions()
        )
        audioDeviceModule = JavaAudioDeviceModule.builder(context)
            .setSamplesReadyCallback { samples ->
                if (!localMuted) localAudioCallback(samples.data.clone(), samples.sampleRate, samples.channelCount)
            }
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .createAudioDeviceModule()
        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(audioDeviceModule)
            .createPeerConnectionFactory()
        configureAudioRouting()
    }

    private fun configureAudioRouting() {
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        @Suppress("DEPRECATION")
        run { manager.isSpeakerphoneOn = true }
    }

    fun startLocalAudioCapture() {
        if (localAudioTrack != null) return
        val source = factory?.createAudioSource(MediaConstraints()) ?: return
        localAudioSource = source
        localAudioTrack = factory?.createAudioTrack("callguard-audio", source)?.apply { setEnabled(true) }
    }

    fun preparePeerConnection(isCaller: Boolean) {
        if (peerConnection != null) return
        startLocalAudioCapture()
        peerConnection = createPeer().also { peer ->
            localAudioTrack?.let { peer?.addTrack(it, listOf("callguard-stream")) }
        }
        if (isCaller) {
            dataChannel = peerConnection?.createDataChannel("callguard-control", DataChannel.Init())
            dataChannel?.let(::observeDataChannel)
        }
    }

    private fun createPeer(iceHandler: (IceCandidate) -> Unit = onLocalIceCandidate): PeerConnection? {
        val config = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        return factory?.createPeerConnection(config, object : PeerConnectionObserverAdapter() {
            override fun onIceCandidate(candidate: IceCandidate?) {
                candidate?.let(iceHandler)
            }

            override fun onConnectionChange(state: PeerConnection.PeerConnectionState?) {
                state?.let {
                    Log.i(TAG, "Peer connection state: $it")
                    onConnectionState(it)
                }
            }

            override fun onTrack(transceiver: RtpTransceiver?) {
                (transceiver?.receiver?.track() as? AudioTrack)?.let {
                    remoteAudioTrack = it
                    it.setEnabled(!remoteMuted)
                    Log.i(TAG, "Remote audio track attached")
                }
            }

            override fun onDataChannel(channel: DataChannel?) {
                channel?.let {
                    dataChannel = it
                    observeDataChannel(it)
                }
            }
        })
    }

    fun createOffer(onCreated: (SessionDescription) -> Unit, onError: (String) -> Unit) {
        preparePeerConnection(true)
        peerConnection?.createOffer(object : SdpObserverAdapter() {
            override fun onCreateSuccess(desc: SessionDescription?) {
                if (desc == null) return
                peerConnection?.setLocalDescription(object : SdpObserverAdapter() {
                    override fun onSetSuccess() = onCreated(desc)
                    override fun onSetFailure(error: String?) = onError(error ?: "offer local SDP 실패")
                }, desc)
            }
            override fun onCreateFailure(error: String?) = onError(error ?: "offer 생성 실패")
        }, MediaConstraints())
    }

    fun receiveOffer(sdp: String, onAnswer: (SessionDescription) -> Unit, onError: (String) -> Unit) {
        preparePeerConnection(false)
        val offer = SessionDescription(SessionDescription.Type.OFFER, sdp)
        peerConnection?.setRemoteDescription(object : SdpObserverAdapter() {
            override fun onSetSuccess() {
                remoteDescriptionSet = true
                drainRemoteCandidates()
                peerConnection?.createAnswer(object : SdpObserverAdapter() {
                    override fun onCreateSuccess(answer: SessionDescription?) {
                        if (answer == null) return
                        peerConnection?.setLocalDescription(object : SdpObserverAdapter() {
                            override fun onSetSuccess() = onAnswer(answer)
                            override fun onSetFailure(error: String?) = onError(error ?: "answer local SDP 실패")
                        }, answer)
                    }
                    override fun onCreateFailure(error: String?) = onError(error ?: "answer 생성 실패")
                }, MediaConstraints())
            }
            override fun onSetFailure(error: String?) = onError(error ?: "offer remote SDP 실패")
        }, offer)
    }

    fun receiveAnswer(sdp: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        peerConnection?.setRemoteDescription(object : SdpObserverAdapter() {
            override fun onSetSuccess() {
                remoteDescriptionSet = true
                drainRemoteCandidates()
                onSuccess()
            }
            override fun onSetFailure(error: String?) = onError(error ?: "answer remote SDP 실패")
        }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    fun addRemoteIceCandidate(candidate: IceCandidate) {
        if (remoteDescriptionSet) peerConnection?.addIceCandidate(candidate)
        else pendingRemoteCandidates.addLast(candidate)
    }

    private fun drainRemoteCandidates() {
        while (pendingRemoteCandidates.isNotEmpty()) peerConnection?.addIceCandidate(pendingRemoteCandidates.removeFirst())
    }

    private fun observeDataChannel(channel: DataChannel) {
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) = Unit
            override fun onStateChange() {
                Log.i(TAG, "DataChannel state: ${channel.state()}")
                if (channel.state() == DataChannel.State.OPEN) flushControlMessages()
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                if (buffer.binary) return
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                handleControlMessage(String(bytes, StandardCharsets.UTF_8))
            }
        })
    }

    private fun handleControlMessage(raw: String) {
        try {
            when (val event = ControlMessageCodec.decode(raw)) {
                is ControlEvent.Speech -> onRemoteSpeech(event)
                is ControlEvent.RemoteKeywordHint -> onRemoteKeywords(event.text)
                is ControlEvent.FraudAlertTriggered -> onFraudAlertTriggered(event.message)
            }
        } catch (error: Exception) {
            Log.e(TAG, "Bad DataChannel payload: $raw", error)
        }
    }

    fun sendSpeechMessage(message: ConversationMessage): ControlSendResult =
        sendControl(ControlMessageCodec.speech(message))

    fun sendKeywordHint(text: String): ControlSendResult =
        sendControl(ControlMessageCodec.keywordHint(text))

    fun sendFraudAlert(message: String): ControlSendResult =
        sendControl(ControlMessageCodec.fraudAlert(message))

    private fun sendControl(message: String): ControlSendResult {
        val channel = dataChannel
        if (channel?.state() == DataChannel.State.OPEN) {
            return if (channel.send(DataChannel.Buffer(ByteBuffer.wrap(message.toByteArray(StandardCharsets.UTF_8)), false))) {
                ControlSendResult.SENT
            } else ControlSendResult.FAILED
        } else if (pendingControlMessages.size < 32) {
            pendingControlMessages.addLast(message)
            return ControlSendResult.QUEUED
        }
        return ControlSendResult.FAILED
    }

    private fun flushControlMessages() {
        while (pendingControlMessages.isNotEmpty()) sendControl(pendingControlMessages.removeFirst())
    }

    fun startLoopbackCall(onOfferCreated: (SessionDescription) -> Unit, onAnswerCreated: (SessionDescription) -> Unit) {
        startLocalAudioCapture()
        var first: PeerConnection? = null
        var second: PeerConnection? = null
        first = createPeer { candidate -> second?.addIceCandidate(candidate) }
        second = createPeer { candidate -> first?.addIceCandidate(candidate) }
        peerConnection = first
        loopbackPeer = second
        localAudioTrack?.let { first?.addTrack(it, listOf("loopback")) }
        first?.createOffer(object : SdpObserverAdapter() {
            override fun onCreateSuccess(offer: SessionDescription?) {
                if (offer == null) return
                first.setLocalDescription(SdpObserverAdapter(), offer)
                second?.setRemoteDescription(object : SdpObserverAdapter() {
                    override fun onSetSuccess() {
                        onOfferCreated(offer)
                        second.createAnswer(object : SdpObserverAdapter() {
                            override fun onCreateSuccess(answer: SessionDescription?) {
                                if (answer == null) return
                                second.setLocalDescription(SdpObserverAdapter(), answer)
                                first.setRemoteDescription(object : SdpObserverAdapter() {
                                    override fun onSetSuccess() = onAnswerCreated(answer)
                                }, answer)
                            }
                        }, MediaConstraints())
                    }
                }, offer)
            }
        }, MediaConstraints())
    }

    fun setLocalAudioMuted(mute: Boolean) {
        localMuted = mute
        localAudioTrack?.setEnabled(!mute)
    }

    fun setRemoteAudioMuted(mute: Boolean) {
        remoteMuted = mute
        remoteAudioTrack?.setEnabled(!mute)
    }

    fun stopCall() {
        dataChannel?.unregisterObserver()
        dataChannel?.close()
        dataChannel?.dispose()
        peerConnection?.close()
        peerConnection?.dispose()
        loopbackPeer?.close()
        loopbackPeer?.dispose()
        localAudioTrack?.dispose()
        localAudioSource?.dispose()
        dataChannel = null
        peerConnection = null
        loopbackPeer = null
        localAudioTrack = null
        remoteAudioTrack = null
        localAudioSource = null
        pendingRemoteCandidates.clear()
        pendingControlMessages.clear()
        remoteDescriptionSet = false
        localMuted = false
        remoteMuted = false
    }

    fun dispose() {
        stopCall()
        factory?.dispose()
        audioDeviceModule?.release()
        factory = null
        audioDeviceModule = null
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        manager.mode = AudioManager.MODE_NORMAL
    }

    companion object { private const val TAG = "WebRtcManager" }
}

open class PeerConnectionObserverAdapter : PeerConnection.Observer {
    override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) = Unit
    override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) = Unit
    override fun onIceCandidate(candidate: IceCandidate?) = Unit
    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
    override fun onAddStream(stream: MediaStream?) = Unit
    override fun onRemoveStream(stream: MediaStream?) = Unit
    override fun onDataChannel(channel: DataChannel?) = Unit
    override fun onRenegotiationNeeded() = Unit
}

open class SdpObserverAdapter : SdpObserver {
    override fun onCreateSuccess(desc: SessionDescription?) = Unit
    override fun onSetSuccess() = Unit
    override fun onCreateFailure(error: String?) { Log.e("WebRtc", "SDP create failed: $error") }
    override fun onSetFailure(error: String?) { Log.e("WebRtc", "SDP set failed: $error") }
}
