package com.nanji.comfyworkbench.data

internal const val SPKI_PIN_PREFIX = "spki:"

internal fun spkiPinValue(fingerprint: String): String =
    SPKI_PIN_PREFIX + fingerprint.trim().lowercase()

internal fun isSpkiPin(pin: String): Boolean =
    pin.trim().startsWith(SPKI_PIN_PREFIX, ignoreCase = true)

/**
 * 已保存 pin 是否匹配当前叶子证书：
 * - `spki:<sha256>` 比对公钥 SubjectPublicKeyInfo，同私钥重签证书后仍然匹配；
 * - 无前缀旧值比对整张证书 DER 指纹，用于升级时兼容并迁移。
 */
internal fun certPinMatchesValue(pin: String, certFingerprint: String, spkiFingerprint: String): Boolean {
    val raw = pin.trim()
    if (raw.isBlank()) return false
    return if (isSpkiPin(raw)) {
        raw.substring(SPKI_PIN_PREFIX.length).trim().equals(spkiFingerprint.trim(), ignoreCase = true)
    } else {
        raw.equals(certFingerprint.trim(), ignoreCase = true)
    }
}
