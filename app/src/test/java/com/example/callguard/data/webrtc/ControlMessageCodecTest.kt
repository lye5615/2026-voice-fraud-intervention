package com.example.callguard.data.webrtc

import com.example.callguard.domain.model.ConversationMessage
import com.example.callguard.domain.model.MessageSource
import com.example.callguard.domain.model.SpeakerLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlMessageCodecTest {
    @Test fun testSpeechRoundTripPreservesIdentityAndDirectionData() {
        val source = ConversationMessage(
            id = "message-1", text = "계좌번호와 OTP를 알려주세요",
            speakerLabel = SpeakerLabel.ME, source = MessageSource.LOCAL,
            timestamp = 1234L, isTestMessage = true
        )
        val decoded = ControlMessageCodec.decode(ControlMessageCodec.speech(source))
        assertEquals(ControlEvent.Speech("message-1", source.text, 1234L, true), decoded)
    }

    @Test fun fraudAlertIsDistinctFromSpeech() {
        val decoded = ControlMessageCodec.decode(ControlMessageCodec.fraudAlert("경고 문구"))
        assertTrue(decoded is ControlEvent.FraudAlertTriggered)
        assertEquals("경고 문구", (decoded as ControlEvent.FraudAlertTriggered).message)
    }
}
