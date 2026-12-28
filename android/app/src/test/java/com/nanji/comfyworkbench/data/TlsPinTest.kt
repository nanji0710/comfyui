package com.nanji.comfyworkbench.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TlsPinTest {

    @Test
    fun spkiPinValue_isPrefixedLowercase() {
        assertEquals("spki:abcd", spkiPinValue("  ABCD "))
        assertTrue(isSpkiPin("spki:abcd"))
        assertTrue(isSpkiPin("SPKI:ABCD"))
        assertFalse(isSpkiPin("abcd"))
    }

    @Test
    fun legacyCertPinMatchesCertFingerprintOnly() {
        val pin = "0123ABCD"
        assertTrue(certPinMatchesValue(pin, "0123abcd", "9999aaaa"))
        assertFalse(certPinMatchesValue(pin, "ffff0000", "0123abcd"))
    }

    @Test
    fun spkiPinSurvivesCertificateRenewalWithSameKey() {
        val pin = spkiPinValue("deadbeef")
        // 同一私钥重签：叶子证书指纹变了，但公钥 SPKI 不变，固定仍应匹配。
        assertTrue(certPinMatchesValue(pin, "old-cert-fp", "deadbeef"))
        assertTrue(certPinMatchesValue(pin, "new-cert-fp", "deadbeef"))
        // 换私钥（真正换服务器身份）必须拒绝。
        assertFalse(certPinMatchesValue(pin, "new-cert-fp", "cafebabe"))
    }

    @Test
    fun serverAnchorRequiresValidFullSha256Match() {
        val h = "a".repeat(64)
        assertTrue(spkiAnchorMatches(h, h.uppercase()))
        assertFalse(spkiAnchorMatches(h, "b".repeat(64)))
        assertFalse(spkiAnchorMatches("", h))
        assertFalse(spkiAnchorMatches("abc", "abc"))
    }

    @Test
    fun blankPinNeverMatches() {
        assertFalse(certPinMatchesValue("", "aaaa", "bbbb"))
        assertFalse(certPinMatchesValue("spki:", "aaaa", "bbbb"))
        assertFalse(certPinMatchesValue("   ", "aaaa", "bbbb"))
    }
}
