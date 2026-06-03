package com.example.callguard.data.signaling

import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import org.java_websocket.client.WebSocketClient
import org.java_websocket.handshake.ServerHandshake
import org.json.JSONObject
import java.net.URI

class WebSocketSignalingClient(
    serverUri: String,
    private val roomId: String
) : SignalingClient {

    private val TAG = "WebSocketSignalingClient"
    private val _events = MutableSharedFlow<SignalingEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<SignalingEvent> = _events

    private var socketClient: WebSocketClient? = null

    init {
        val uri = try {
            URI(serverUri)
        } catch (e: Exception) {
            Log.e(TAG, "Invalid URI: $serverUri")
            URI("ws://127.0.0.1:8080")
        }

        socketClient = object : WebSocketClient(uri) {
            override fun onOpen(handshakedata: ServerHandshake?) {
                Log.d(TAG, "WebSocket Opened. Joining room: $roomId")
                joinRoom()
            }

            override fun onMessage(message: String?) {
                Log.d(TAG, "Received message: $message")
                message?.let { handleMessage(it) }
            }

            override fun onClose(code: Int, reason: String?, remote: Boolean) {
                Log.d(TAG, "WebSocket Closed. Code: $code, Reason: $reason")
            }

            override fun onError(ex: Exception?) {
                Log.e(TAG, "WebSocket Error: ${ex?.message}")
            }
        }
    }

    override fun connect() {
        Log.d(TAG, "Connecting to WebSocket signaling server...")
        try {
            socketClient?.connect()
        } catch (e: Exception) {
            Log.e(TAG, "Connection failed: ${e.message}")
        }
    }

    override fun sendOffer(sdp: String) {
        val json = JSONObject().apply {
            put("type", "offer")
            put("sdp", sdp)
            put("roomId", roomId)
        }
        sendMessage(json.toString())
    }

    override fun sendAnswer(sdp: String) {
        val json = JSONObject().apply {
            put("type", "answer")
            put("sdp", sdp)
            put("roomId", roomId)
        }
        sendMessage(json.toString())
    }

    override fun sendIceCandidate(sdpMid: String, sdpMLineIndex: Int, sdp: String) {
        val json = JSONObject().apply {
            put("type", "candidate")
            put("sdpMid", sdpMid)
            put("sdpMLineIndex", sdpMLineIndex)
            put("sdp", sdp)
            put("roomId", roomId)
        }
        sendMessage(json.toString())
    }

    override fun sendTranscript(text: String, isFinal: Boolean) {
        val json = JSONObject().apply {
            put("type", "transcript")
            put("text", text)
            put("isFinal", isFinal)
            put("roomId", roomId)
        }
        sendMessage(json.toString())
    }

    override fun sendCallEnd() {
        val json = JSONObject().apply {
            put("type", "leave")
            put("roomId", roomId)
        }
        sendMessage(json.toString())
        _events.tryEmit(SignalingEvent.CallEnded)
    }

    override fun disconnect() {
        Log.d(TAG, "Disconnecting from signaling...")
        try {
            socketClient?.close()
        } catch (e: Exception) {
            Log.e(TAG, "Disconnect failed: ${e.message}")
        }
    }

    private fun joinRoom() {
        val json = JSONObject().apply {
            put("type", "join")
            put("roomId", roomId)
        }
        sendMessage(json.toString())
    }

    private fun sendMessage(msg: String) {
        if (socketClient?.isOpen == true) {
            socketClient?.send(msg)
            Log.d(TAG, "Sent message: $msg")
        } else {
            Log.w(TAG, "Cannot send. Socket is not open.")
        }
    }

    private fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            val type = json.optString("type")
            Log.d(TAG, "Parsed message type: $type")

            when (type) {
                "offer" -> {
                    val sdp = json.getString("sdp")
                    _events.tryEmit(SignalingEvent.OfferReceived(sdp))
                }
                "answer" -> {
                    val sdp = json.getString("sdp")
                    _events.tryEmit(SignalingEvent.AnswerReceived(sdp))
                }
                "candidate" -> {
                    val sdpMid = json.getString("sdpMid")
                    val sdpMLineIndex = json.getInt("sdpMLineIndex")
                    val sdp = json.getString("sdp")
                    _events.tryEmit(SignalingEvent.IceCandidateReceived(sdpMid, sdpMLineIndex, sdp))
                }
                "transcript" -> {
                    val text = json.getString("text")
                    val isFinal = json.getBoolean("isFinal")
                    _events.tryEmit(SignalingEvent.TranscriptReceived(text, isFinal))
                }
                "leave" -> {
                    _events.tryEmit(SignalingEvent.CallEnded)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "JSON parsing error: ${e.message}")
        }
    }
}
