package com.nanji.comfyworkbench

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.nanji.comfyworkbench.data.Settings
import com.nanji.comfyworkbench.data.TlsTrust
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 全局 Coil 配置：图片走 Tailscale 时链路可能很慢，默认的 10 秒超时会让大图请求被中断
 * （服务端日志表现为客户端 Connection lost）。这里把读超时放宽到 60 秒并允许重试，
 * 慢链路上「缩略图能看、点开大图一直转」的问题会少很多。
 *
 * 同时接入 TlsTrust：所有 HTTPS 图片请求走系统 CA + 私网自签证书 TOFU 指纹校验。
 */
class WorkbenchApp : Application(), ImageLoaderFactory {

    /** 应用级协程作用域：登出等收尾请求不能跟着页面/Activity 一起被取消。 */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun newImageLoader(): ImageLoader {
        val settings = Settings(applicationContext)
        return ImageLoader.Builder(this)
            .okHttpClient {
                OkHttpClient.Builder()
                    .sslSocketFactory(
                        TlsTrust.socketFactory(settings),
                        TlsTrust.trustManager(settings),
                    )
                    .hostnameVerifier(TlsTrust.hostnameVerifierFor(settings))
                    .connectTimeout(12, TimeUnit.SECONDS)
                    .readTimeout(120, TimeUnit.SECONDS)
                    .writeTimeout(30, TimeUnit.SECONDS)
                    .callTimeout(180, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(true)
                    // 图片请求手动附带 Cookie 头；绝不跟随便携 Cookie 的 3xx 重定向到其他主机。
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .build()
            }
            .crossfade(true)
            // 服务端图片接口返回 private/no-store 防止中间代理缓存；App 端缓存 key 已包含身份与线路，
            // 忽略响应缓存头，让 Coil 按自身策略把缩略图/原图落到磁盘缓存。
            .respectCacheHeaders(false)
            .build()
    }
}

