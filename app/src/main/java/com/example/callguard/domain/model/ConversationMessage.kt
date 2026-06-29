package com.example.callguard.domain.model

import java.util.UUID

enum class SpeakerLabel { ME, REMOTE, SYSTEM }
enum class MessageSource { LOCAL, REMOTE, SYSTEM }

data class ConversationMessage(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val speakerLabel: SpeakerLabel,
    val source: MessageSource,
    val timestamp: Long = System.currentTimeMillis(),
    val isTestMessage: Boolean = false,
    val isFinal: Boolean = true
)

object DetectionRoutingPolicy {
    fun shouldAnalyze(message: ConversationMessage): Boolean =
        message.source == MessageSource.REMOTE && message.isFinal
}
