package com.anibox.core.network

import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * 全端共享 OkHttpClient 底座：
 * - 统一复用同一个 Dispatcher 线程池与 ConnectionPool，杜绝十余个 Client 各自创建独立线程池与连接池造成内存、线程与 TLS 握手浪费；
 * - 支持在 Android 5.0-6.0 等老系统启动早期通过 [installLegacyTls] 注入 Conscrypt 与扩展现代根证书信任链，
 *   确保所有业务客户端在旧系统上正常完成 HTTPS 握手；
 * - 业务方仅需调用 `newBuilder(...)` / `newInsecureBuilder(...)` 定制超时、拦截器或 Cache，即可零开销共享底层连接与线程资源。
 */
object SharedHttpClient {
    private val sharedDispatcher: Dispatcher = Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 16
    }

    private val sharedConnectionPool: ConnectionPool = ConnectionPool(
        maxIdleConnections = 16,
        keepAliveDuration = 5,
        timeUnit = TimeUnit.MINUTES,
    )

    private val initLock = Any()

    @Volatile
    private var legacySocketFactory: SSLSocketFactory? = null

    @Volatile
    private var legacyTrustManager: X509TrustManager? = null

    @Volatile
    private var legacyInsecureSocketFactory: SSLSocketFactory? = null

    @Volatile
    private var cachedBase: OkHttpClient? = null

    @Volatile
    private var cachedInsecureBase: OkHttpClient? = null

    /**
     * 供宿主在 Android < 7.0（API 21-23）启动早期注入现代 TLS 引擎与合并根证书信任管理器。
     * 调用后会重置尚未固化的共享底座实例，后续所有请求立即生效。
     */
    fun installLegacyTls(
        socketFactory: SSLSocketFactory,
        trustManager: X509TrustManager,
        insecureSocketFactoryOverride: SSLSocketFactory? = null,
    ) {
        synchronized(initLock) {
            legacySocketFactory = socketFactory
            legacyTrustManager = trustManager
            legacyInsecureSocketFactory = insecureSocketFactoryOverride
            cachedBase = null
            cachedInsecureBase = null
        }
    }

    val base: OkHttpClient
        get() = cachedBase ?: synchronized(initLock) {
            cachedBase ?: buildBaseClient().also { cachedBase = it }
        }

    private fun buildBaseClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .dispatcher(sharedDispatcher)
            .connectionPool(sharedConnectionPool)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
        val sf = legacySocketFactory
        val tm = legacyTrustManager
        if (sf != null && tm != null) {
            builder.sslSocketFactory(sf, tm)
            builder.connectionSpecs(
                listOf(
                    ConnectionSpec.MODERN_TLS,
                    ConnectionSpec.COMPATIBLE_TLS,
                    ConnectionSpec.CLEARTEXT,
                ),
            )
        }
        return builder.build()
    }

    private val trustAllManager: X509TrustManager by lazy {
        object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
    }

    private val defaultInsecureSocketFactory: SSLSocketFactory by lazy {
        val ssl = SSLContext.getInstance("TLS")
        ssl.init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        ssl.socketFactory
    }

    /** 供局域网自签名 HTTPS NAS / 网盘源复用（同样共享底层连接池与 Dispatcher）。 */
    val insecureBase: OkHttpClient
        get() = cachedInsecureBase ?: synchronized(initLock) {
            cachedInsecureBase ?: base.newBuilder()
                .sslSocketFactory(legacyInsecureSocketFactory ?: defaultInsecureSocketFactory, trustAllManager)
                .hostnameVerifier { _, _ -> true }
                .build()
                .also { cachedInsecureBase = it }
        }

    fun newBuilder(): OkHttpClient.Builder = base.newBuilder()

    fun newInsecureBuilder(): OkHttpClient.Builder = insecureBase.newBuilder()
}
