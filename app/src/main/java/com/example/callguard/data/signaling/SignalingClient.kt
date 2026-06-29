package com.example.callguard.data.signaling

import android.util.Log
import com.example.callguard.domain.config.DetectionConfig
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class SignalingRole { CALLER, CALLEE }

sealed class SignalingEvent {
    data class RoomJoined(val role: SignalingRole, val peerCount: Int) : SignalingEvent()
    object PeerReady : SignalingEvent()
    data class OfferReceived(val sdp: String) : SignalingEvent()
    data class AnswerReceived(val sdp: String) : SignalingEvent()
    data class IceCandidateReceived(val sdpMid: String?, val sdpMLineIndex: Int, val sdp: String) : SignalingEvent()
    object CallEnded : SignalingEvent()
    object PeerLeft : SignalingEvent()
    data class Error(val message: String) : SignalingEvent()
}

interface SignalingClient {
    val events: SharedFlow<SignalingEvent>
    fun connect(serverUrl: String, roomId: String)
    fun sendOffer(sdp: String)
    fun sendAnswer(sdp: String)
    fun sendIceCandidate(sdpMid: String?, sdpMLineIndex: Int, sdp: String)
    fun sendCallEnd()
    fun disconnect()
}

object SignalingMessageCodec {
    fun join(roomId: String, clientId: String) = JSONObject()
        .put("type", "join").put("roomId", roomId).put("clientId", clientId).toString()
    fun session(type: String, roomId: String, sdp: String) = JSONObject()
        .put("type", type).put("roomId", roomId).put("sdp", sdp).toString()
    fun candidate(roomId: String, mid: String?, line: Int, sdp: String) = JSONObject()
        .put("type", "ice-candidate").put("roomId", roomId).put("sdpMid", mid)
        .put("sdpMLineIndex", line).put("candidate", sdp).toString()
    fun simple(type: String, roomId: String) = JSONObject().put("type", type).put("roomId", roomId).toString()

    fun decode(raw: String): SignalingEvent? {
        val json = JSONObject(raw)
        return when (json.getString("type")) {
            "room-joined" -> SignalingEvent.RoomJoined(
                if (json.getString("role") == "caller") SignalingRole.CALLER else SignalingRole.CALLEE,
                json.optInt("peerCount", 1)
            )
            "peer-ready" -> SignalingEvent.PeerReady
            "offer" -> SignalingEvent.OfferReceived(json.getString("sdp"))
            "answer" -> SignalingEvent.AnswerReceived(json.getString("sdp"))
            "ice-candidate" -> SignalingEvent.IceCandidateReceived(
                json.optString("sdpMid").takeIf { it.isNotBlank() && it != "null" },
                json.getInt("sdpMLineIndex"), json.getString("candidate")
            )
            "hangup" -> SignalingEvent.CallEnded
            "peer-left" -> SignalingEvent.PeerLeft
            "error" -> SignalingEvent.Error(json.optString("message", "알 수 없는 signaling 오류"))
            else -> null
        }
    }
}

class WebSocketSignalingClient : SignalingClient {
    private val _events = MutableSharedFlow<SignalingEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<SignalingEvent> = _events
    private val client = OkHttpClient.Builder()
        .connectTimeout(DetectionConfig.SIGNALING_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    private var socket: WebSocket? = null
    private var roomId = ""
    private val clientId = UUID.randomUUID().toString()
    @Volatile private var intentionallyClosing = false

    override fun connect(serverUrl: String, roomId: String) {
        disconnect()
        intentionallyClosing = false
        this.roomId = roomId
        val request = Request.Builder().url(serverUrl).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i(TAG, "Signaling connected: $serverUrl room=$roomId")
                webSocket.send(SignalingMessageCodec.join(roomId, clientId))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    SignalingMessageCodec.decode(text)?.let { _events.tryEmit(it) }
                } catch (error: Exception) {
                    Log.e(TAG, "Invalid signaling message: $text", error)
                    _events.tryEmit(SignalingEvent.Error("잘못된 서버 메시지: ${error.message}"))
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "Signaling failure", t)
                if (!intentionallyClosing) _events.tryEmit(SignalingEvent.Error("서버 연결 실패: ${t.message}"))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!intentionallyClosing) _events.tryEmit(SignalingEvent.Error("서버 연결 종료: $reason"))
            }
        })
    }

    override fun sendOffer(sdp: String) = send(SignalingMessageCodec.session("offer", roomId, sdp))
    override fun sendAnswer(sdp: String) = send(SignalingMessageCodec.session("answer", roomId, sdp))
    override fun sendIceCandidate(sdpMid: String?, sdpMLineIndex: Int, sdp: String) =
        send(SignalingMessageCodec.candidate(roomId, sdpMid, sdpMLineIndex, sdp))
    override fun sendCallEnd() = send(SignalingMessageCodec.simple("hangup", roomId))

    private fun send(message: String) {
        if (socket?.send(message) != true) _events.tryEmit(SignalingEvent.Error("signaling 메시지를 보낼 수 없습니다."))
    }

    override fun disconnect() {
        intentionallyClosing = true
        socket?.close(1000, "client disconnect")
        socket = null
    }

    companion object { private const val TAG = "SignalingClient" }
}
