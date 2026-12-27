package com.kitty.agent.agent.web

import com.kitty.agent.agent.AgentTrace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * 统一搜索 Provider 接口：免 Key 引擎与后续 API Key 适配器共用同一契约。
 * 实现约定：失败一律抛可读异常（IllegalStateException/ToolException），由
 * 调用方（WebTools / WebSearchTool）记日志后降级到下一个后端，不在实现内部静默吞错。
 */
interface WebSearchProvider {
    val id: String
    val displayName: String
    val requiresApiKey: Boolean
    /** 结构化搜索，返回按引擎排序的原始结果（相关性排序由上层 rankHits 统一处理）。 */
    suspend fun search(query: String, count: Int): List<WebSearchItem>
    /** 服务端渲染抓取；不支持的 provider 返回 null（默认）。 */
    suspend fun fetch(url: String, maxChars: Int): FetchedPage? = null
}

data class WebSearchItem(val title: String, val url: String, val snippet: String)

/** Provider 注册表：免 Key 引擎清单、id 解析与构造。 */
object SearchProviders {
    const val KEENABLE = "keenable"
    const val BING_LOCAL = "bing_local"

    /** 免 Key 且国内直连可用的引擎（按默认优先级排序：API 优先、抓取兜底）。 */
    val FREE_IDS = listOf(KEENABLE, BING_LOCAL)

    fun isFree(id: String?): Boolean = id in FREE_IDS

    /** id → 显示名；兼容旧 keyed 引擎 id（SearchEngine）。 */
    fun labelOf(id: String?): String? = when (id) {
        KEENABLE -> "Keenable"
        BING_LOCAL -> "Bing"
        else -> SearchEngine.from(id)?.label
    }

    fun byId(id: String?, client: OkHttpClient): WebSearchProvider? = when (id) {
        KEENABLE -> KeenableProvider(client)
        BING_LOCAL -> BingLocalProvider(client)
        else -> null
    }
}

private val providerJson = Json { ignoreUnknownKeys = true }
private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

private const val PROVIDER_TAG = "WebSearchProvider"

/** 绑定协程取消的同步执行：协程结束/取消时取消 OkHttp 调用。 */
private suspend fun <T> execCall(call: okhttp3.Call, block: (okhttp3.Response) -> T): T {
    val handle = currentCoroutineContext().job.invokeOnCompletion { call.cancel() }
    return try {
        call.execute().use(block)
    } finally {
        handle.dispose()
    }
}

// ---------------- Keenable 公共搜索/抓取（移植自 Kelivo keenable_search_service.dart） ----------------

@Serializable
private data class KeenableItem(
    val title: String = "",
    val url: String = "",
    val link: String = "",
    val snippet: String = "",
    val content: String = "",
    val description: String = "",
)

@Serializable
private data class KeenableSearchResp(val results: List<KeenableItem> = emptyList())

@Serializable
private data class KeenableFetchResp(
    val url: String = "",
    val title: String = "",
    val content: String = "",
)

/**
 * Keenable 免 Key 公共端点：无 Key 走 /v1/search/public 与 /v1/fetch/public，
 * 仅带 X-Keenable-Title 头（与 Kelivo 一致）；结构化 JSON、无反爬，实测 1–2s 返回。
 */
class KeenableProvider(
    client: OkHttpClient,
    private val baseUrl: String = "https://api.keenable.ai",
) : WebSearchProvider {
    override val id = SearchProviders.KEENABLE
    override val displayName = "Keenable"
    override val requiresApiKey = false

    private val http = client.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    override suspend fun search(query: String, count: Int): List<WebSearchItem> {
        val q = query.trim().take(200)
        val n = count.coerceIn(1, 10)
        val body = providerJson.encodeToString(
            KeenableSearchReq.serializer(),
            KeenableSearchReq(query = q, maxResults = n),
        )
        val request = Request.Builder()
            .url(searchUrl)
            .header("Content-Type", "application/json")
            .header("X-Keenable-Title", APP_TITLE)
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        val text = execCall(http.newCall(request)) { resp ->
            val payload = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Keenable search HTTP ${resp.code}: ${AgentTrace.preview(payload, 200)}")
            }
            payload
        }
        val resp = providerJson.decodeFromString<KeenableSearchResp>(text)
        val items = resp.results.mapNotNull { item ->
            // Kelivo 的字段兜底：url?:link、snippet?:content?:description
            val url = item.url.trim().ifBlank { item.link.trim() }
            if (url.isBlank()) return@mapNotNull null
            WebSearchItem(
                title = item.title.trim(),
                url = url,
                snippet = item.snippet.ifBlank { item.content.ifBlank { item.description } }.trim(),
            )
        }
        if (items.isEmpty()) throw IllegalStateException("Keenable 未返回结果")
        return items
    }

    override suspend fun fetch(url: String, maxChars: Int): FetchedPage? {
        require(url.startsWith("http://") || url.startsWith("https://")) { "仅支持 http/https URL" }
        val target = fetchUrl.toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("url", url)
            .addQueryParameter("max_chars", maxChars.coerceIn(500, 50_000).toString())
            .build()
        val request = Request.Builder()
            .url(target)
            .header("X-Keenable-Title", APP_TITLE)
            .get()
            .build()
        val text = execCall(http.newCall(request)) { resp ->
            val payload = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Keenable fetch HTTP ${resp.code}")
            }
            payload
        }
        val resp = providerJson.decodeFromString<KeenableFetchResp>(text)
        if (resp.content.isBlank()) return null
        return FetchedPage(resp.title.ifBlank { url }, resp.url.ifBlank { url }, resp.content)
    }

    companion object {
        const val APP_TITLE = "Kelivo"
    }

    private val searchUrl = "$baseUrl/v1/search/public"
    private val fetchUrl = "$baseUrl/v1/fetch/public"
}

@Serializable
private data class KeenableSearchReq(val query: String, val maxResults: Int = 5)

// ---------------- Bing 本地抓取（RikkaHub BingSearchService + Kelivo bing_search_service 调优并集） ----------------

/**
 * 免 Key Bing HTML 抓取。移植要点：
 *   - RikkaHub：Referer + SRCHHPGUSR cookie + 5s 快速失败
 *   - Kelivo：Sec-Fetch-* 全套 + Chrome/133 UA + 明确排除 mkt=cn / cc=cn（会污染结果排序）
 *   - setlang 跟随 query 语言（中文 zh-Hans / 英文 en）
 */
class BingLocalProvider(
    client: OkHttpClient,
    private val baseUrl: String = "https://www.bing.com",
) : WebSearchProvider {
    override val id = SearchProviders.BING_LOCAL
    override val displayName = "Bing"
    override val requiresApiKey = false

    private val http = client.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .cookieJar(object : CookieJar {
            private val store = HashMap<String, MutableList<Cookie>>()
            override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(store) {
                val now = System.currentTimeMillis()
                store[url.host]?.removeAll { it.expiresAt < now }
                store[url.host].orEmpty().filter { it.matches(url) }
            }

            override fun saveFromResponse(url: HttpUrl, list: List<Cookie>) {
                synchronized(store) {
                    store.getOrPut(url.host) { ArrayList() }.apply {
                        removeAll { cookie -> list.any { it.name == cookie.name && it.path == cookie.path } }
                        addAll(list)
                    }
                }
            }
        })
        .build()

    override suspend fun search(query: String, count: Int): List<WebSearchItem> = withContext(Dispatchers.IO) {
        val q = query.trim().take(200)
        val cjk = q.anyCjk()
        val url = "$baseUrl/search".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("q", q)
            // Kelivo 实证：mkt=cn / cc=cn 会让 Bing 返回无关结果，明确不带
            .addQueryParameter("setlang", if (cjk) "zh-Hans" else "en")
            .build()
        val doc = getDocument(url)
        val items = doc.select("li.b_algo").mapNotNull { element ->
            val link = element.selectFirst("h2 a") ?: return@mapNotNull null
            val href = link.absUrl("href").ifBlank { link.attr("href") }
            if (href.isBlank()) return@mapNotNull null
            WebSearchItem(
                title = link.text().trim().ifBlank { href },
                url = decodeBingUrl(href),
                snippet = element.selectFirst(".b_caption p")?.text()?.trim()
                    ?: element.selectFirst("p")?.text()?.trim().orEmpty(),
            )
        }
        if (items.isEmpty()) {
            throw IllegalStateException("Bing 未返回结构化结果（可能被反爬拦截）")
        }
        AgentTrace.info(PROVIDER_TAG, "Bing 抓取成功 条数=${items.size} query=$q")
        items
    }

    private suspend fun getDocument(url: HttpUrl): Document {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Referer", "https://www.bing.com/")
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .header("Accept-Encoding", "gzip, deflate")
            // RikkaHub：SRCHHPGUSR 是 Bing 反爬的关键信号
            .header("Cookie", "SRCHHPGUSR=ULSR=1")
            // Kelivo：完整 Sec-Fetch 头
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", "same-origin")
            .header("Sec-Fetch-User", "?1")
            .header("Upgrade-Insecure-Requests", "1")
            .get()
            .build()
        return execCall(http.newCall(request)) { resp ->
            if (resp.code == 202) {
                throw IllegalStateException("Bing 反爬拦截（HTTP 202 challenge）")
            }
            if (!resp.isSuccessful) {
                throw IllegalStateException("Bing HTTP ${resp.code}")
            }
            resp.body ?: throw IllegalStateException("Bing 空响应")
            val contentType = resp.header("Content-Type").orEmpty()
            val charset = runCatching {
                Regex("charset=([^;]+)", RegexOption.IGNORE_CASE)
                    .find(contentType)?.groupValues?.getOrNull(1)?.trim()?.trim('"')
                    ?.let(Charset::forName)
            }.getOrNull()
            Jsoup.parse(ByteArrayInputStream(resp.peekBody(4L * 1024 * 1024).bytes()), charset?.name(), url.toString())
        }
    }

    private fun decodeBingUrl(href: String): String {
        val url = href.toHttpUrlOrNull() ?: return href
        val raw = url.queryParameter("u") ?: return href
        if (!raw.startsWith("a1")) return href
        return runCatching {
            val encoded = raw.substring(2)
            val padded = encoded + "=".repeat((4 - encoded.length % 4) % 4)
            String(Base64.getUrlDecoder().decode(padded), Charsets.UTF_8)
        }.getOrDefault(href)
    }

    private companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36"
    }
}

private fun String.anyCjk(): Boolean = any { it.code in 0x4E00..0x9FFF }

// ---------------- Jina Reader 免 Key 抓取兜底（r.jina.ai，服务端渲染） ----------------

/**
 * r.jina.ai 免 Key Reader：把任意网页转成 Markdown 纯文本，能读 JS 页面。
 * 免 Key 有速率限制且偶发慢响应，仅作为抓取链兜底（调用方用短超时包裹，失败即降级）。
 */
class JinaReaderProvider(
    client: OkHttpClient,
    private val baseUrl: String = "https://r.jina.ai",
) : WebSearchProvider {
    override val id = "jina_reader"
    override val displayName = "Jina Reader"
    override val requiresApiKey = false

    private val http = client.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    override suspend fun search(query: String, count: Int): List<WebSearchItem> =
        throw UnsupportedOperationException("Jina Reader 仅支持抓取，不支持搜索")

    override suspend fun fetch(url: String, maxChars: Int): FetchedPage? {
        require(url.startsWith("http://") || url.startsWith("https://")) { "仅支持 http/https URL" }
        val text = execCall(http.newCall(Request.Builder().url("$baseUrl/$url").get().build())) { resp ->
            val payload = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Jina HTTP ${resp.code}")
            }
            payload
        }
        if (text.isBlank()) return null
        // Reader 返回 Markdown，首行通常是 "Title: xxx"
        val title = text.lineSequence().firstOrNull { it.startsWith("Title:") }
            ?.removePrefix("Title:")?.trim().orEmpty()
        return FetchedPage(title.ifBlank { url }, url, text)
    }
}
