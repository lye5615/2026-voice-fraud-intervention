package com.example.callguard.domain.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationMessageTest {
    @Test fun onlyFinalRemoteMessagesAreAnalyzed() {
        assertFalse(DetectionRoutingPolicy.shouldAnalyze(message(MessageSource.LOCAL)))
        assertFalse(DetectionRoutingPolicy.shouldAnalyze(message(MessageSource.SYSTEM)))
        assertFalse(DetectionRoutingPolicy.shouldAnalyze(message(MessageSource.REMOTE, isFinal = false)))
        assertTrue(DetectionRoutingPolicy.shouldAnalyze(message(MessageSource.REMOTE)))
    }

    private fun message(source: MessageSource, isFinal: Boolean = true) = ConversationMessage(
        text = "계좌 OTP", speakerLabel = when (source) {
            MessageSource.LOCAL -> SpeakerLabel.ME
            MessageSource.REMOTE -> SpeakerLabel.REMOTE
            MessageSource.SYSTEM -> SpeakerLabel.SYSTEM
        }, source = source, isFinal = isFinal
    )
}
