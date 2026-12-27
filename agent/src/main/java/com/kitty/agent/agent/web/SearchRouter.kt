package com.kitty.agent.agent.web

import com.kitty.agent.agent.AgentTrace

/**
 * L3 · SearchRouter：按 engine 路由到对应 provider，工具层只认这一个入口。
 *
 * 配置来源（由上层 AgentRunner 从设置注入）：
 *   - engine       : 选中的搜索引擎（default = DeepSeek）
 *   - searchApiKey : 聚合/官方搜索服务的 Key
 *   - deepseekKey  : 可与主 LLM 共用（DeepSeek 场景）；为空则用 searchApiKey
 *
 * 设计：任一 provider 失败不崩，抛出可读异常由上层工具转 isError 结果，
 * 模型可自行换引擎/换词重试。
 */
class SearchRouter(
    private val engine: SearchEngine,
    private val searchApiKey: String,
    private val deepseekKey: String = "",
    private val serpBaseUrl: String = "https://www.searchapi.io/api/v1/search",
    private val policy: SearchPolicy = SearchPolicy(),
) {
    private val provider: SearchProvider = buildProvider(engine)

    private fun buildProvider(e: SearchEngine): SearchProvider = when (e) {
        SearchEngine.DEEPSEEK -> DeepSeekProvider(
            apiKey = deepseekKey.ifBlank { searchApiKey },
        )
        SearchEngine.BAIDU -> BaiduProvider(apiKey = searchApiKey)
        SearchEngine.BING, SearchEngine.SOGOU, SearchEngine.GOOGLE -> SerpProvider(
            apiKey = searchApiKey, engine = e, baseUrl = serpBaseUrl,
        )
    }

    suspend fun searchMarkdown(query: String, count: Int): String {
        val n = count.coerceIn(1, policy.maxResults)
        AgentTrace.info("WebSearch", "引擎=${engine.label}(${engine.id}) query=$query count=$n")
        val results = try {
            provider.search(query, n)
        } catch (e: Exception) {
            AgentTrace.warn("WebSearch", "搜索引擎 ${engine.label} 失败 query=$query：${e.message}", e)
            throw e
        }
        AgentTrace.info("WebSearch", "引擎=${engine.label} 返回 ${results.size} 条结果 query=$query")
        return results.toMarkdown(policy)
    }

    suspend fun fetchText(url: String): String = provider.fetch(url).content.take(policy.maxTotalChars * 2)
}
