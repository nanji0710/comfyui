package com.nanji.comfyworkbench

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 全局 Coil 配置：图片走 Tailscale 时链路可能很慢，默认的 10 秒超时会让大图请求被中断
 * （服务端日志表现为客户端 Connection lost）。这里把读超时放宽到 60 秒并允许重试，
 * 慢链路上「缩略图能看、点开大图一直转」的问题会少很多。
 */
class WorkbenchApp : Application(), ImageLoaderFactory {

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .okHttpClient {
                OkHttpClient.Builder()
                    .connectTimeout(12, TimeUnit.SECONDS)
                    .readTimeout(120, TimeUnit.SECONDS)
                    .writeTimeout(30, TimeUnit.SECONDS)
                    .callTimeout(180, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(true)
                    .build()
            }
            .crossfade(true)
            .build()
}

