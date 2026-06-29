package com.example.callguard.domain.config

import java.util.Locale

data class KeywordRule(val canonical: String, val aliases: Set<String> = emptySet())

object DetectionConfig {
    const val FIRST_WARNING_UNIQUE_COUNT = 3
    const val REWARNING_NEW_UNIQUE_COUNT = 1
    const val SIGNALING_PORT = 8080
    const val SIGNALING_TIMEOUT_MS = 20_000L
    const val WARNING_MESSAGE = "이 통화는 녹음되고 있습니다. 개인정보 요구에 주의해주시기 바랍니다."

    val keywordRules = listOf(
        KeywordRule("계좌", setOf("안전 계좌", "안전계좌")),
        KeywordRule("OTP", setOf("오티피", "일회용 비밀번호")),
        KeywordRule("비밀번호", setOf("패스워드")),
        KeywordRule("송금", setOf("이체", "입금")),
        KeywordRule("검찰", setOf("검사", "검찰청")),
        KeywordRule("수사", setOf("수사관", "조사 중")),
        KeywordRule("원격제어", setOf("원격 제어", "원격 조종")),
        KeywordRule("앱 설치", setOf("앱설치", "어플 설치", "애플리케이션 설치")),
        KeywordRule("지금 바로", setOf("당장", "즉시")),
        KeywordRule("긴급", setOf("급합니다", "긴급 상황")),
        KeywordRule("대포통장", setOf("대포 통장")),
        KeywordRule("주민등록번호", setOf("주민 번호", "주민번호"))
    )

    val voskGrammar: String by lazy {
        val words = keywordRules.flatMap { listOf(it.canonical) + it.aliases }.distinct() + "[unk]"
        words.joinToString(prefix = "[", postfix = "]") { "\"${it.replace("\"", "\\\"")}\"" }
    }

    fun normalize(text: String): String = text
        .lowercase(Locale.KOREAN)
        .replace(Regex("[\\p{Punct}·…]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    fun findCanonicalKeywords(text: String): Set<String> {
        val normalized = normalize(text)
        if (normalized.isBlank()) return emptySet()
        return keywordRules.mapNotNullTo(linkedSetOf()) { rule ->
            val candidates = listOf(rule.canonical) + rule.aliases
            rule.canonical.takeIf { candidates.any { normalize(it) in normalized } }
        }
    }
}

/** Pure state machine used by the service and unit tests to suppress duplicate dialogs. */
class WarningGate {
    private var visible = false
    private var acknowledgedCount = 0

    fun onRiskCount(uniqueCount: Int): Boolean {
        if (visible || uniqueCount < DetectionConfig.FIRST_WARNING_UNIQUE_COUNT) return false
        val trigger = acknowledgedCount == 0 ||
            uniqueCount >= acknowledgedCount + DetectionConfig.REWARNING_NEW_UNIQUE_COUNT
        if (trigger) visible = true
        return trigger
    }

    fun dismiss(currentCount: Int) {
        acknowledgedCount = currentCount
        visible = false
    }

    fun reset() {
        acknowledgedCount = 0
        visible = false
    }
}
