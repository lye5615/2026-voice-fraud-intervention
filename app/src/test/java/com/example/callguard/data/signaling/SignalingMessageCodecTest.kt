package com.example.callguard.data.signaling

import org.junit.Assert.*
import org.junit.Test

class SignalingMessageCodecTest {
    @Test fun decodesRoomAndIceMessages() {
        val joined = SignalingMessageCodec.decode("""{"type":"room-joined","role":"caller","peerCount":1}""")
        assertEquals(SignalingEvent.RoomJoined(SignalingRole.CALLER, 1), joined)
        val ice = SignalingMessageCodec.decode("""{"type":"ice-candidate","sdpMid":"audio","sdpMLineIndex":0,"candidate":"candidate-x"}""")
        assertEquals(SignalingEvent.IceCandidateReceived("audio", 0, "candidate-x"), ice)
    }

    @Test fun encodesJoin() {
        val message = SignalingMessageCodec.join("room", "client")
        assertTrue(message.contains("\"type\":\"join\""))
        assertTrue(message.contains("\"roomId\":\"room\""))
    }
}
