package com.kitty.agent.agent.web

import com.kitty.agent.agent.AgentTrace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * L3 · 联网搜索多引擎可切换层（okhttp 实现，零新增依赖）。
 *
 * ★ 引擎可达性事实（2026-12）：
 *   - DeepSeek：官方在售 POST api.deepseek.com/v1/tools/search，与 LLM 同一把 Key。
 *   - 百度：官方在售 POST qianfan.baidubce.com/v2/ai_search/web_search，中文内容更省、有免费额度。
 *   - Bing：官方 API 已退役（2025-08 下线）→ 只能走聚合 SERP engine=bing。
 *   - 搜狗：无官方开放 API → 走聚合 SERP engine=sogou。
 *   - Google：CSE 存量 2027 终止 → 走聚合 SERP engine=google。
 *   因此"一个接口切 bing/百度/搜狗/google"的正解是【聚合 SERP】（本文件 SerpProvider，
 *   一个 key + engine 参数），百度可另走官方 provider 更省。
 *
 * 与现有 WebTools 的关系：本类是【新增的可切引擎后端】，WebTools 的
 * Tavily→Bing(scrape)→DuckDuckGo(scrape)→WebView 兜底保持不变；上层工具按配置选用本类。
 */

/** 引擎 id 与聚合 SERP 的 engine 参数对齐。 */
enum class SearchEngine(val id: String, val label: String) {
    DEEPSEEK("deepseek", "DeepSeek"),
    BAIDU("baidu", "百度"),
    BING("bing", "Bing"),
    SOGOU("sogou", "搜狗"),
    GOOGLE("google", "Google"),
    ;
    companion object {
        fun from(value: String?): SearchEngine? = value?.trim()?.lowercase()?.let { v ->
            entries.firstOrNull { it.id == v || it.name.lowercase() == v }
        }
    }
}

data class NormalizedSearchResult(
    val title: String, val url: String, val snippet: String,
    val source: String? = null, val date: String? = null,
)
data class FetchedPage(val title: String, val url: String, val content: String)
data class SearchPolicy(
    val defaultCount: Int = 5, val maxResults: Int = 8,
    val maxCharsPerResult: Int = 900, val maxTotalChars: Int = 6000,
)

interface SearchProvider {
    val engine: SearchEngine
    suspend fun search(query: String, count: Int): List<NormalizedSearchResult>
    suspend fun fetch(url: String): FetchedPage
}

private val searchJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
    // 外层 WebSearchTool 有 25s 总超时；这里让单次搜索 HTTP 请求更快失败回退。
    .connectTimeout(10, TimeUnit.SECONDS)
    .readTimeout(12, TimeUnit.SECONDS)
    .callTimeout(15, TimeUnit.SECONDS)
    .build()

private const val HTTP_TAG = "WebSearchHttp"

/** 响应体只取一小段用于排错，且压成一行，避免日志爆炸。 */
private fun snippet(body: String, limit: Int = AgentTrace.NETWORK_LOG_PREVIEW_CHARS): String =
    AgentTrace.preview(body, limit)

private suspend fun okPost(client: OkHttpClient, url: String, bodyJson: String, bearer: String): String =
    withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url)
            .header("Authorization", "Bearer $bearer")
            .post(bodyJson.toRequestBody(JSON_MEDIA))
            .build()
        AgentTrace.info(HTTP_TAG, "POST $url 参数=$bodyJson")
        try {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    AgentTrace.warn(
                        HTTP_TAG,
                        "POST失败 $url HTTP ${resp.code} 参数=$bodyJson 响应=${snippet(body)}",
                    )
                    throw IllegalStateException("HTTP ${resp.code}")
                }
                AgentTrace.info(HTTP_TAG, "POST成功 $url HTTP ${resp.code} 字节=${body.length}")
                body
            }
        } catch (e: Exception) {
            // 网络层异常（超时/连接失败等）也记下 URL 与参数，避免日志里只有 query 没有细节。
            if (e.message?.startsWith("HTTP ") != true) {
                AgentTrace.warn(HTTP_TAG, "POST异常 $url 参数=$bodyJson：${e.message}", e)
            }
            throw e
        }
    }

private suspend fun okGet(client: OkHttpClient, url: String, bearer: String): String =
    withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).header("Authorization", "Bearer $bearer").get().build()
        AgentTrace.info(HTTP_TAG, "GET $url")
        try {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    AgentTrace.warn(
                        HTTP_TAG,
                        "GET失败 $url HTTP ${resp.code} 响应=${snippet(body)}",
                    )
                    throw IllegalStateException("HTTP ${resp.code}")
                }
                AgentTrace.info(HTTP_TAG, "GET成功 $url HTTP ${resp.code} 字节=${body.length}")
                body
            }
        } catch (e: Exception) {
            if (e.message?.startsWith("HTTP ") != true) {
                AgentTrace.warn(HTTP_TAG, "GET异常 $url：${e.message}", e)
            }
            throw e
        }
    }

// ---------------- DeepSeek 官方 ----------------
@Serializable private data class DsReq(val query: String, val count: Int = 5, val need_content: Boolean = false)
@Serializable private data class DsDto(
    val title: String = "", val url: String = "", val snippet: String = "",
    val summary: String = "", val site_name: String? = null, val date: String? = null,
)
@Serializable private data class DsResp(val results: List<DsDto> = emptyList())
@Serializable private data class DsFetchReq(val url: String)

class DeepSeekProvider(
    private val apiKey: String,
    private val baseUrl: String = "https://api.deepseek.com",
    private val client: OkHttpClient = defaultHttpClient(),
) : SearchProvider {
    override val engine = SearchEngine.DEEPSEEK
    override suspend fun search(query: String, count: Int): List<NormalizedSearchResult> {
        val req = searchJson.encodeToString(DsReq.serializer(), DsReq(query.trim().take(128), count))
        val resp = searchJson.decodeFromString<DsResp>(okPost(client, "$baseUrl/v1/tools/search", req, apiKey))
        return resp.results.map {
            NormalizedSearchResult(it.title, it.url, it.summary.ifBlank { it.snippet }, it.site_name, it.date)
        }
    }
    override suspend fun fetch(url: String): FetchedPage {
        val req = searchJson.encodeToString(DsFetchReq.serializer(), DsFetchReq(url.take(8192)))
        val raw = okPost(client, "$baseUrl/v1/tools/fetch", req, apiKey)
        val obj = searchJson.decodeFromString<Map<String, String>>(raw)
        return FetchedPage(obj["title"] ?: url, url, obj["content"] ?: "")
    }
}

// ---------------- 百度千帆官方 ----------------
@Serializable private data class BaiduMsg(val role: String = "user", val content: String)
@Serializable private data class BaiduResource(val type: String = "web", val top_k: Int = 5)
@Serializable private data class BaiduReq(
    val messages: List<BaiduMsg>,
    val search_source: String = "baidu_search_v2",
    val edition: String = "standard",
    val resource_type_filter: List<BaiduResource> = listOf(BaiduResource()),
)
@Serializable private data class BaiduRef(
    val title: String = "", val url: String = "", val snippet: String = "",
    val website: String? = null, val date: String? = null,
)
@Serializable private data class BaiduResp(
    val references: List<BaiduRef> = emptyList(), val code: String? = null, val message: String? = null,
)

class BaiduProvider(
    private val apiKey: String,
    private val client: OkHttpClient = defaultHttpClient(),
) : SearchProvider {
    override val engine = SearchEngine.BAIDU
    override suspend fun search(query: String, count: Int): List<NormalizedSearchResult> {
        val req = searchJson.encodeToString(
            BaiduReq.serializer(),
            BaiduReq(
                messages = listOf(BaiduMsg(content = query.trim().take(128))),
                resource_type_filter = listOf(BaiduResource(top_k = count.coerceIn(1, 20))),
            ),
        )
        val resp = searchJson.decodeFromString<BaiduResp>(
            okPost(client, "https://qianfan.baidubce.com/v2/ai_search/web_search", req, apiKey),
        )
        check(resp.code.isNullOrBlank()) { "百度搜索错误 ${resp.code}: ${resp.message.orEmpty()}" }
        return resp.references.map { NormalizedSearchResult(it.title, it.url, it.snippet, it.website, it.date) }
    }
    override suspend fun fetch(url: String): FetchedPage = jinaFetch(url, client)
}

// ---------------- 聚合 SERP（bing/sogou/google/baidu 统一路径） ----------------
@Serializable private data class SerpItem(
    val title: String = "", val link: String = "", val snippet: String = "",
    val source: String? = null, val date: String? = null,
)
@Serializable private data class SerpResp(val organic_results: List<SerpItem> = emptyList())

/** 以 SearchApi.io 为例的聚合 SERP。换 SerpAPI/SearchApi.io 只需改 baseUrl 与 DTO 字段名。 */
class SerpProvider(
    private val apiKey: String,
    override val engine: SearchEngine,
    private val baseUrl: String = "https://www.searchapi.io/api/v1/search",
    private val client: OkHttpClient = defaultHttpClient(),
) : SearchProvider {
    init { require(engine != SearchEngine.DEEPSEEK) { "SerpProvider 不接 deepseek" } }
    override suspend fun search(query: String, count: Int): List<NormalizedSearchResult> {
        val q = URLEncoder.encode(query.trim().take(500), "UTF-8")
        val resp = searchJson.decodeFromString<SerpResp>(
            okGet(client, "$baseUrl?engine=${engine.id}&q=$q", apiKey),
        )
        return resp.organic_results.take(count.coerceIn(1, 20)).map {
            NormalizedSearchResult(it.title, it.link, it.snippet, it.source, it.date)
        }
    }
    override suspend fun fetch(url: String): FetchedPage = jinaFetch(url, client)
}

private suspend fun jinaFetch(url: String, client: OkHttpClient): FetchedPage {
    require(url.startsWith("http://") || url.startsWith("https://")) { "仅支持 http/https URL" }
    val text = okGet(client, "https://r.jina.ai/$url", "")
    return FetchedPage(url, url, text)
}

/** 把统一结果投影成给模型读的 Markdown（带来源链接，双层截断控 token）。 */
fun List<NormalizedSearchResult>.toMarkdown(policy: SearchPolicy = SearchPolicy()): String {
    if (isEmpty()) return "No results."
    var total = 0
    val sb = StringBuilder()
    for ((i, r) in withIndex()) {
        if (i >= policy.maxResults || total >= policy.maxTotalChars) break
        val snippet = r.snippet.take(policy.maxCharsPerResult)
        val line = "${i + 1}. **${r.title.take(200)}**\n   ${r.url}\n   $snippet\n"
        if (total + line.length > policy.maxTotalChars) break
        sb.append(line)
        total += line.length
    }
    return sb.toString().ifBlank { "No results." }
}
