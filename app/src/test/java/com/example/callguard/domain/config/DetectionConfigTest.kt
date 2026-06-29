package com.example.callguard.domain.config

import org.junit.Assert.*
import org.junit.Test

class DetectionConfigTest {
    @Test fun normalizesAliases() {
        assertEquals(setOf("OTP", "원격제어", "앱 설치"),
            DetectionConfig.findCanonicalKeywords("오티피와 원격 제어 앱설치가 필요합니다!"))
    }

    @Test fun duplicateKeywordCountsOnce() {
        assertEquals(setOf("계좌"), DetectionConfig.findCanonicalKeywords("계좌 계좌 안전 계좌"))
    }

    @Test fun warnsAtThreeAndSuppressesDuplicates() {
        val gate = WarningGate()
        assertFalse(gate.onRiskCount(2))
        assertTrue(gate.onRiskCount(3))
        assertFalse(gate.onRiskCount(4))
    }

    @Test fun warnsAgainAfterDismissAndNewUniqueKeyword() {
        val gate = WarningGate()
        assertTrue(gate.onRiskCount(3))
        gate.dismiss(3)
        assertFalse(gate.onRiskCount(3))
        assertTrue(gate.onRiskCount(4))
    }

    @Test fun resetStartsNewCall() {
        val gate = WarningGate()
        assertTrue(gate.onRiskCount(3))
        gate.reset()
        assertTrue(gate.onRiskCount(3))
    }
}
