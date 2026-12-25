package com.anibox.core.network

import okhttp3.ConnectionPool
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

    val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dispatcher(sharedDispatcher)
            .connectionPool(sharedConnectionPool)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val trustAllManager: X509TrustManager by lazy {
        object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
    }

    private val insecureSocketFactory: SSLSocketFactory by lazy {
        val ssl = SSLContext.getInstance("TLS")
        ssl.init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        ssl.socketFactory
    }

    /** 供局域网自签名 HTTPS NAS / 网盘源复用（同样共享底层连接池与 Dispatcher）。 */
    val insecureBase: OkHttpClient by lazy {
        base.newBuilder()
            .sslSocketFactory(insecureSocketFactory, trustAllManager)
            .hostnameVerifier { _, _ -> true }
            .build()
    }

    fun newBuilder(): OkHttpClient.Builder = base.newBuilder()

    fun newInsecureBuilder(): OkHttpClient.Builder = insecureBase.newBuilder()
}
