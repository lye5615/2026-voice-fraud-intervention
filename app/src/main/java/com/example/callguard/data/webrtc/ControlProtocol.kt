package com.example.callguard.data.webrtc

import com.example.callguard.domain.model.ConversationMessage
import org.json.JSONObject

enum class ControlSendResult { SENT, QUEUED, FAILED }

sealed class ControlEvent {
    data class Speech(
        val id: String,
        val text: String,
        val timestamp: Long,
        val isTestMessage: Boolean
    ) : ControlEvent()
    data class RemoteKeywordHint(val text: String) : ControlEvent()
    data class FraudAlertTriggered(val message: String) : ControlEvent()
}

object ControlMessageCodec {
    const val FRAUD_TEXT_MESSAGE = "FRAUD_TEXT_MESSAGE"
    const val SPEECH_TRANSCRIPT = "SPEECH_TRANSCRIPT"
    const val REMOTE_KEYWORD_HINT = "REMOTE_KEYWORD_HINT"
    const val FRAUD_ALERT_TRIGGERED = "FRAUD_ALERT_TRIGGERED"

    fun speech(message: ConversationMessage): String = JSONObject()
        .put("type", if (message.isTestMessage) FRAUD_TEXT_MESSAGE else SPEECH_TRANSCRIPT)
        .put("id", message.id)
        .put("text", message.text)
        .put("timestamp", message.timestamp)
        .put("isTestMessage", message.isTestMessage)
        .toString()

    fun keywordHint(text: String): String = JSONObject()
        .put("type", REMOTE_KEYWORD_HINT).put("text", text).toString()

    fun fraudAlert(message: String): String = JSONObject()
        .put("type", FRAUD_ALERT_TRIGGERED).put("message", message).toString()

    fun decode(raw: String): ControlEvent {
        val json = JSONObject(raw)
        return when (json.getString("type")) {
            FRAUD_TEXT_MESSAGE, SPEECH_TRANSCRIPT -> ControlEvent.Speech(
                id = json.getString("id"),
                text = json.getString("text"),
                timestamp = json.getLong("timestamp"),
                isTestMessage = json.optBoolean("isTestMessage", false)
            )
            REMOTE_KEYWORD_HINT -> ControlEvent.RemoteKeywordHint(json.getString("text"))
            FRAUD_ALERT_TRIGGERED -> ControlEvent.FraudAlertTriggered(json.getString("message"))
            else -> throw IllegalArgumentException("Unknown control event: ${json.getString("type")}")
        }
    }
}
