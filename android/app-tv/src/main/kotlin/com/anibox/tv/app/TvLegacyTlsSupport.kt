package com.anibox.tv.app

import android.content.Context
import android.os.Build
import android.util.Log
import com.anibox.core.network.SharedHttpClient
import com.anibox.tv.R
import org.conscrypt.Conscrypt
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Security
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Android 5.0–6.0（API 21–23）老系统 HTTPS / TLS 兼容性补丁：
 * 1. 注册 Conscrypt（BoringSSL）安全提供程序，使老旧电视/盒子具备现代 TLS 1.2 / 1.3 与 ECDHE-GCM / ChaCha20 套件；
 * 2. 合并 Android 系统默认 CA 与内置现代官方根证书（ISRG Root X1/X2、GTS Root R1/R4、DigiCert G2/G3、GlobalSign、USERTrust），
 *    解决 Android 5.1 根证书库过期导致连不上 690075.xyz、cnb.cool、GitHub、TMDB、Bangumi、弹弹play 的握手失败；
 * 3. Android 7.0+（API 24+）完全跳过，零运行时开销。
 */
object TvLegacyTlsSupport {
    private const val TAG = "AniBoxTvTls"
    private val installed = AtomicBoolean(false)

    fun installIfNeeded(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) return
        if (!installed.compareAndSet(false, true)) return

        val appCtx = context.applicationContext
        val conscryptProvider = runCatching {
            val provider = Conscrypt.newProvider()
            Security.insertProviderAt(provider, 1)
            provider
        }.onFailure { err ->
            Log.w(TAG, "Conscrypt provider unavailable, falling back to platform TLSv1.2: ${err.message}")
        }.getOrNull()

        val systemTm = loadDefaultTrustManager()
        val extraTm = loadBundledExtraTrustManager(appCtx)
        val mergedTm = when {
            systemTm != null && extraTm != null -> CompositeX509TrustManager(listOf(systemTm, extraTm))
            extraTm != null -> extraTm
            systemTm != null -> systemTm
            else -> return
        }

        val secureSsl = runCatching {
            val ctx = if (conscryptProvider != null) {
                SSLContext.getInstance("TLS", conscryptProvider)
            } else {
                SSLContext.getInstance("TLSv1.2")
            }
            ctx.init(null, arrayOf<TrustManager>(mergedTm), SecureRandom())
            TlsModernSocketFactory(ctx.socketFactory)
        }.onFailure { err ->
            Log.e(TAG, "Failed to initialize legacy secure SSLContext: ${err.message}")
        }.getOrNull() ?: return

        val insecureSsl = runCatching {
            val trustAll = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val ctx = if (conscryptProvider != null) {
                SSLContext.getInstance("TLS", conscryptProvider)
            } else {
                SSLContext.getInstance("TLSv1.2")
            }
            ctx.init(null, arrayOf<TrustManager>(trustAll), SecureRandom())
            TlsModernSocketFactory(ctx.socketFactory)
        }.getOrNull()

        SharedHttpClient.installLegacyTls(
            socketFactory = secureSsl,
            trustManager = mergedTm,
            insecureSocketFactoryOverride = insecureSsl,
        )
        runCatching {
            HttpsURLConnection.setDefaultSSLSocketFactory(secureSsl)
        }
        Log.i(
            TAG,
            "Installed legacy TLS support for API ${Build.VERSION.SDK_INT} (conscrypt=${conscryptProvider != null}, extraCA=${extraTm != null})",
        )
    }

    private fun loadDefaultTrustManager(): X509TrustManager? = runCatching {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
    }.getOrNull()

    private fun loadBundledExtraTrustManager(context: Context): X509TrustManager? = runCatching {
        val cf = CertificateFactory.getInstance("X.509")
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        var count = 0
        // res/raw/legacy_extra_roots.crt 为从 JDK cacerts 导出的公共 CA 根证书
        context.resources.openRawResource(R.raw.legacy_extra_roots).buffered().use { ins ->
            val certs = cf.generateCertificates(ins)
            for (cert in certs) {
                ks.setCertificateEntry("legacy_ca_${count++}", cert)
            }
        }
        if (count == 0) return@runCatching null
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(ks)
        tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
    }.onFailure { err ->
        Log.w(TAG, "Failed to load bundled legacy CA roots: ${err.message}")
    }.getOrNull()

    /**
     * 组合证书校验器：任一内置可信库（系统 CA 或官方现代根证书）校验证书链通过即放行，否则抛出证书异常。
     */
    private class CompositeX509TrustManager(
        private val delegates: List<X509TrustManager>,
    ) : X509TrustManager {
        private val accepted: Array<X509Certificate> =
            delegates.flatMap { it.acceptedIssuers.toList() }.toTypedArray()

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            var lastErr: CertificateException? = null
            for (tm in delegates) {
                try {
                    tm.checkClientTrusted(chain, authType)
                    return
                } catch (e: CertificateException) {
                    lastErr = e
                }
            }
            throw lastErr ?: CertificateException("No TrustManager validated client certificate")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            var lastErr: CertificateException? = null
            for (tm in delegates) {
                try {
                    tm.checkServerTrusted(chain, authType)
                    return
                } catch (e: CertificateException) {
                    lastErr = e
                }
            }
            throw lastErr ?: CertificateException("No TrustManager validated server certificate")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = accepted.clone()
    }

    /**
     * 确保老系统新建的 SSLSocket 显式启用可用的 TLSv1.3 / TLSv1.2 协议。
     */
    private class TlsModernSocketFactory(
        private val delegate: SSLSocketFactory,
    ) : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket =
            patch(delegate.createSocket(s, host, port, autoClose))

        override fun createSocket(host: String?, port: Int): Socket =
            patch(delegate.createSocket(host, port))

        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            patch(delegate.createSocket(host, port, localHost, localPort))

        override fun createSocket(host: InetAddress?, port: Int): Socket =
            patch(delegate.createSocket(host, port))

        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            patch(delegate.createSocket(address, port, localAddress, localPort))

        private fun patch(socket: Socket): Socket {
            if (socket is SSLSocket) {
                val supported = socket.supportedProtocols.orEmpty().toSet()
                val preferred = listOf("TLSv1.3", "TLSv1.2").filter { it in supported }
                if (preferred.isNotEmpty()) {
                    runCatching { socket.enabledProtocols = preferred.toTypedArray() }
                }
            }
            return socket
        }
    }
}
