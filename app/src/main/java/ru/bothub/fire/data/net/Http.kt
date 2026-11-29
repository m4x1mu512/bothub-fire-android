package ru.bothub.fire.data.net

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** Общий HTTP-клиент приложения: короткие таймауты, авто-повтор при обрыве. */
object Http {
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)      // для WebSocket: держим соединение живым
            .retryOnConnectionFailure(true)
            .build()
    }

    fun get(url: String, headers: Map<String, String> = emptyMap()): Request {
        val b = Request.Builder().url(url)
        headers.forEach { (k, v) -> b.header(k, v) }
        return b.build()
    }

    fun postJson(url: String, json: String, headers: Map<String, String> = emptyMap()): Request {
        val b = Request.Builder().url(url)
            .post(json.toRequestBody("application/json; charset=utf-8".toMediaType()))
        headers.forEach { (k, v) -> b.header(k, v) }
        return b.build()
    }
}
