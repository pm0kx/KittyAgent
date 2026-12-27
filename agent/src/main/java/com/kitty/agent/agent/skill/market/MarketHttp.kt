package com.kitty.agent.agent.skill.market

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 市场 HTTP 与 JSON 的共享配置，跟随 302（SkillHub 下载跳转 COS 需要）。 */
object MarketHttp {
    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    suspend fun <T> getJson(url: String, strategy: DeserializationStrategy<T>): T {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "KittyAgent-Market/1.0")
            .get()
            .build()
        return executeCancellable(request) { response ->
            val body = response.body?.string()
            if (!response.isSuccessful) {
                throw MarketHttpException(response.code, body?.take(200).orEmpty())
            }
            if (body.isNullOrBlank()) throw MarketHttpException(response.code, "空响应体")
            json.decodeFromString(strategy, body)
        }
    }

    suspend fun <T> postJson(
        url: String,
        bodyJson: String,
        strategy: DeserializationStrategy<T>,
    ): T {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "KittyAgent-Market/1.0")
            .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return executeCancellable(request) { response ->
            val body = response.body?.string()
            if (!response.isSuccessful) {
                throw MarketHttpException(response.code, body?.take(200).orEmpty())
            }
            if (body.isNullOrBlank()) throw MarketHttpException(response.code, "空响应体")
            json.decodeFromString(strategy, body)
        }
    }

    suspend fun getBytes(url: String): ByteArray {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "KittyAgent-Market/1.0")
            .get()
            .build()
        return executeCancellable(request) { response ->
            if (!response.isSuccessful) {
                throw MarketHttpException(response.code, response.body?.string()?.take(200).orEmpty())
            }
            response.body?.bytes() ?: throw MarketHttpException(response.code, "空下载内容")
        }
    }

    /**
     * 统一执行入口：协程取消时主动 cancel OkHttp call，并把 OkHttp 抛出的
     * java.io.IOException: Canceled 归一化为 CancellationException。
     * 否则取消会被上层 runCatching 当成普通失败，展示成「加载失败: io was cancelled」。
     */
    private suspend fun <T> executeCancellable(
        request: Request,
        block: (okhttp3.Response) -> T,
    ): T = withContext(Dispatchers.IO) {
        val call: Call = client.newCall(request)
        currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
        try {
            call.execute().use(block)
        } catch (e: IOException) {
            if (!isActive || call.isCanceled()) {
                throw CancellationException("Market request cancelled", e)
            }
            throw e
        }
    }
}

class MarketHttpException(val code: Int, val detail: String) :
    Exception("HTTP $code${if (detail.isNotBlank()) ": $detail" else ""}")
