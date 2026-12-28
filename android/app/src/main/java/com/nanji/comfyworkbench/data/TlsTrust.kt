package com.nanji.comfyworkbench.data

import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

/**
 * HTTPS 证书校验：
 * 1. 先走 Android 系统 CA 校验（公网证书正常通过）；
 * 2. 局域网 / Tailscale 私网地址使用服务端自签证书时，按 host 做 TOFU 公钥固定：
 *    首次连接记住叶子证书公钥 SPKI SHA-256（连同证书到期时间），同私钥重签证书（如
 *    LAN IP/Tailscale IP 变化更新 SAN）不影响信任；证书身份/私钥变化直接拒绝；
 *    旧版整张证书指纹 pin 在首次验证通过后自动迁移为 SPKI pin；
 * 3. 即使是系统 CA 验证成功的私网连接，也会记录叶子证书指纹——绝不允许第一次走系统信任、
 *    第二次被自签证书当成“首次 TOFU”接管；
 * 4. 所有固定证书路径都会校验有效期与 SAN/主机名，过期或被替换的旧证书不再被接受。
 */
object TlsTrust {
    private val hostHint = ThreadLocal<String?>()

    private fun systemTrustManager(): X509TrustManager {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private fun fingerprint(cert: X509Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        return digest.joinToString("") { String.format("%02x", it) }
    }

    /** 公钥 SubjectPublicKeyInfo 的 SHA-256；证书因 SAN/有效期用同一私钥重签后保持不变。 */
    private fun spkiFingerprint(cert: X509Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded)
        return digest.joinToString("") { String.format("%02x", it) }
    }

    private fun expiryOf(cert: X509Certificate): Long = cert.notAfter.time / 1000

    /** 校验已保存 pin 并兼容迁移：旧版整张证书指纹匹配后升级为公钥 SPKI pin。 */
    private fun acceptPin(
        settings: Settings,
        host: String,
        record: Pair<String, Long>,
        cert: X509Certificate,
        certFp: String,
        spkiFp: String,
    ): Boolean {
        if (!certPinMatchesValue(record.first, certFp, spkiFp)) return false
        val expiry = expiryOf(cert)
        if (!isSpkiPin(record.first)) {
            settings.rememberCertPin(host, spkiPinValue(spkiFp), expiry)
        } else if (expiry > 0 && expiry != record.second) {
            // 同私钥重签延长有效期后同步刷新 pin 到期时间，避免续签后误判过期。
            settings.rememberCertPin(host, spkiPinValue(spkiFp), expiry)
        }
        return true
    }

    private fun normalizeHost(raw: String): String =
        raw.trim().lowercase().removeSurrounding("[", "]").trimEnd('.')

    private fun isIpLiteral(host: String): Boolean =
        host.contains(":") || Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(host)

    private fun canonicalIp(value: String): String? = runCatching {
        InetAddress.getByName(value.trim().removeSurrounding("[", "]")).hostAddress?.lowercase()
    }.getOrNull()

    private fun dnsMatches(pattern: String, host: String): Boolean {
        val p = pattern.trim().lowercase().trimEnd('.')
        val h = host.trim().lowercase().trimEnd('.')
        if (!p.contains('*')) return p == h
        if (!p.startsWith("*.") || p.count { it == '*' } != 1) return false
        val suffix = p.substring(1) // ".example.com"
        if (!h.endsWith(suffix)) return false
        val left = h.removeSuffix(suffix)
        return left.isNotEmpty() && !left.contains('.')
    }

    /** 自签/固定证书必须覆盖目标主机（DNS SAN 支持单层通配符，IP SAN 精确匹配）。 */
    private fun certMatchesHost(cert: X509Certificate, hostRaw: String): Boolean {
        val host = normalizeHost(hostRaw)
        if (host.isBlank()) return false
        val ipHost = isIpLiteral(host)
        val sans = runCatching { cert.subjectAlternativeNames }.getOrNull() ?: return false
        for (entry in sans) {
            if (entry == null || entry.size < 2) continue
            val type = (entry[0] as? Number)?.toInt() ?: continue
            val value = entry[1] as? String ?: continue
            if (type == 2 && !ipHost && dnsMatches(value, host)) return true
            if (type == 7 && ipHost) {
                val expected = canonicalIp(host) ?: continue
                val actual = canonicalIp(value) ?: continue
                if (expected == actual) return true
            }
        }
        return false
    }

    private fun systemTrusted(
        delegate: X509TrustManager,
        chain: Array<X509Certificate>,
        authType: String?,
    ): Boolean {
        return try {
            delegate.checkServerTrusted(chain, authType ?: "RSA")
            true
        } catch (_: CertificateException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000

    private fun pinActive(record: Pair<String, Long>?): Boolean {
        if (record == null) return false
        return record.second <= 0L || record.second > nowSeconds()
    }

    private fun verify(
        settings: Settings,
        delegate: X509TrustManager,
        chain: Array<X509Certificate>?,
        authType: String?,
        hostRaw: String,
    ) {
        if (chain.isNullOrEmpty()) throw CertificateException("服务器没有提供证书")
        val leaf = chain[0]
        val fp = fingerprint(leaf)
        val spkiFp = spkiFingerprint(leaf)
        val host = normalizeHost(hostRaw)
        if (host.isBlank()) {
            // 拿不到目标主机的回调路径：只接受系统 CA 信任；自签证书必须由 3 参回调或 socket 提供 host。
            leaf.checkValidity()
            if (systemTrusted(delegate, chain, authType)) return
            throw CertificateException("无法确认目标主机，拒绝自签证书")
        }

        val isPrivate = UrlPolicy.isPrivateHost(host)
        val record = settings.certPinRecord(host)
        val activePin = pinActive(record)

        if (systemTrusted(delegate, chain, authType)) {
            leaf.checkValidity()
            if (isPrivate) {
                // 必须先完成主机名校验，再写入任何 pin/信任标记；否则拒绝握手前就会把错误证书固定下来。
                if (!certMatchesHost(leaf, host)) {
                    throw CertificateException("服务器证书与主机名不匹配")
                }
                // 系统 CA 信任的私网证书（如 Tailscale Funnel/ACME）不固定叶子 SPKI，避免正常换钥后断连；
                // 只记录“曾由系统 CA 验证”的标记，阻止后续被自签证书降级接管。
                settings.markSystemTrustedHost(host)
                if (record != null) settings.forgetCertPin(host)
            }
            return
        }

        if (!isPrivate) {
            throw CertificateException("服务器证书不受系统信任")
        }
        leaf.checkValidity()
        if (!certMatchesHost(leaf, host)) {
            throw CertificateException("服务器证书与主机名不匹配")
        }
        if (settings.isSystemTrustedHost(host)) {
            throw CertificateException("该主机曾通过系统 CA 验证，拒绝改用自签证书")
        }
        if (record != null) {
            if (!activePin) {
                // 旧 pin 已过期也不能自动重新 TOFU：必须由用户在“重置证书信任”里显式清除 pin 后重登。
                throw CertificateException("服务器证书固定已过期，请重置证书信任后重新连接")
            }
            if (!acceptPin(settings, host, record, leaf, fp, spkiFp)) {
                throw CertificateException("服务器证书指纹已变化，已拒绝连接")
            }
            return
        }

        // 仅首次连接（该 host 从未固定过证书）才可能固定新证书：
        // - 还没有 server_id 时，只允许对用户填写的主地址做首次 TOFU 固定；
        // - 已有 server_id 时，新私网主机的证书 SPKI 必须等于受信任线路上 /api/health 声明的 LAN 证书 SPKI。
        val pinnedServerId = settings.serverId.trim()
        if (pinnedServerId.isBlank()) {
            val primaryHost = normalizeHost(UrlPolicy.hostOf(settings.baseUrl))
            if (primaryHost.isBlank() || primaryHost != host) {
                throw CertificateException("服务器证书尚未通过主地址建立信任")
            }
        } else {
            val anchor = settings.serverLanSpkiFor(pinnedServerId)
            if (anchor.isBlank() || !spkiAnchorMatches(anchor, spkiFp)) {
                throw CertificateException("服务器证书公钥未与已固定的服务器身份匹配，已拒绝连接")
            }
        }
        settings.rememberCertPin(host, spkiPinValue(spkiFp), expiryOf(leaf))
    }

    private class PinnedTrustManager(private val settings: Settings) : X509ExtendedTrustManager() {
        private val delegate = systemTrustManager()

        override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {
            throw CertificateException("不接受客户端证书")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = delegate.acceptedIssuers

        override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?, socket: Socket?) {
            throw CertificateException("不接受客户端证书")
        }

        override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?, engine: SSLEngine?) {
            throw CertificateException("不接受客户端证书")
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {
            verify(settings, delegate, chain, authType, hostHint.get().orEmpty())
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?, socket: Socket?) {
            val ssl = socket as? SSLSocket
            // 优先使用本次 socket 的真实目标主机，避免线程复用时 ThreadLocal 残留旧 host。
            val host = ssl?.handshakeSession?.peerHost?.takeIf { it.isNotBlank() }
                ?: hostHint.get()
                ?: ssl?.inetAddress?.hostAddress
                ?: ""
            verify(settings, delegate, chain, authType, host)
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?, engine: SSLEngine?) {
            val host = hostHint.get() ?: engine?.peerHost ?: ""
            verify(settings, delegate, chain, authType, host)
        }
    }

    /** 记录每次连接的目标 host，供 TrustManager 在无 host 参数的回调里做 TOFU 固定。 */
    private class HostAwareSocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {
        private fun remember(host: String?): String {
            if (!host.isNullOrBlank()) hostHint.set(host)
            return host.orEmpty()
        }

        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        override fun createSocket(socket: Socket, host: String, port: Int, autoClose: Boolean): Socket {
            remember(host)
            return delegate.createSocket(socket, host, port, autoClose)
        }

        override fun createSocket(host: String, port: Int): Socket {
            remember(host)
            return delegate.createSocket(host, port)
        }

        override fun createSocket(
            host: String,
            port: Int,
            localHost: InetAddress,
            localPort: Int,
        ): Socket {
            remember(host)
            return delegate.createSocket(host, port, localHost, localPort)
        }

        override fun createSocket(host: InetAddress, port: Int): Socket {
            remember(host.hostAddress)
            return delegate.createSocket(host, port)
        }

        override fun createSocket(
            address: InetAddress,
            port: Int,
            localAddress: InetAddress,
            localPort: Int,
        ): Socket {
            remember(address.hostAddress)
            return delegate.createSocket(address, port, localAddress, localPort)
        }
    }

    private fun hostnameVerifier(settings: Settings): HostnameVerifier {
        val defaultVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
        return HostnameVerifier { hostname, session ->
            if (defaultVerifier.verify(hostname, session)) {
                true
            } else {
                val host = normalizeHost(hostname)
                val leaf = session.peerCertificates.firstOrNull() as? X509Certificate
                val record = settings.certPinRecord(host)
                val fp = leaf?.let { fingerprint(it) }
                val spkiFp = leaf?.let { spkiFingerprint(it) }
                val valid = if (leaf != null) runCatching { leaf.checkValidity() }.isSuccess else false
                val matched = leaf != null &&
                    record != null &&
                    fp != null &&
                    spkiFp != null &&
                    valid &&
                    pinActive(record) &&
                    certPinMatchesValue(record.first, fp, spkiFp) &&
                    certMatchesHost(leaf, host)
                if (matched) {
                    acceptPin(settings, host, record!!, leaf!!, fp!!, spkiFp!!)
                }
                matched
            }
        }
    }

    // SSLContext 可复用：信任逻辑每次读取共享 SharedPreferences，证书 pin 更新即时生效，
    // 复用后同一条 HTTPS 连接才能继续走 keep-alive/TLS 会话恢复，而不是每个请求重握手。
    @Volatile
    private var sharedContext: SSLContext? = null
    private val contextLock = Any()

    private fun sslContext(settings: Settings): SSLContext {
        sharedContext?.let { return it }
        return synchronized(contextLock) {
            sharedContext?.let { return@synchronized it }
            val context = SSLContext.getInstance("TLS")
            context.init(null, arrayOf(PinnedTrustManager(settings)), SecureRandom())
            sharedContext = context
            context
        }
    }

    fun configure(conn: HttpsURLConnection, settings: Settings) {
        conn.sslSocketFactory = HostAwareSocketFactory(sslContext(settings).socketFactory)
        conn.hostnameVerifier = hostnameVerifier(settings)
    }

    fun socketFactory(settings: Settings): SSLSocketFactory =
        HostAwareSocketFactory(sslContext(settings).socketFactory)

    fun trustManager(settings: Settings): X509TrustManager = PinnedTrustManager(settings)

    fun hostnameVerifierFor(settings: Settings): HostnameVerifier = hostnameVerifier(settings)

    fun certFingerprint(cert: X509Certificate): String = fingerprint(cert)
}
