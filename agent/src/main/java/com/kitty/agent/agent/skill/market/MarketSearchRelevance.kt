package com.kitty.agent.agent.skill.market

/**
 * 搜索结果相关性守门：服务端语义/模糊召回可能混入与关键词无关的高下载量条目
 * （例如搜 "gr" 返回 grassland/grain 招投标雷达），这里按字面相关度重排并剔除噪声。
 *
 * 分级（大小写不敏感）：
 *   3 = 展示名含关键词
 *   2 = slug 词命中（超短拉丁词要求独立 token 精确等于关键词，避免子串误命中）
 *   1 = 描述含关键词
 *   0 = 无字面命中（纯语义召回）
 *
 * 过滤策略：存在高相关命中时剔除低相关噪声；全无字面命中时保留服务端语义结果，
 * 避免误杀中英文同义词搜索。同级保持服务端原有顺序。
 */
object MarketSearchRelevance {

    fun filter(query: String, items: List<MarketSkill>): List<MarketSkill> {
        val q = query.trim().lowercase()
        if (q.isEmpty() || items.isEmpty()) return items

        val graded = items.map { it to grade(q, it) }
        val best = graded.maxOfOrNull { it.second } ?: 0
        val shortLatin = isShortLatin(q)
        // 超短拉丁词描述子串几乎必然误命中（program/group/grassland 都含 "gr"），只保留强命中；
        // 其余关键词保留描述命中，仅剔除完全无字面命中的纯语义噪声，避免误杀同义词搜索。
        val keepThreshold = when {
            shortLatin -> 2
            best >= 1 -> 1
            else -> 0
        }
        return graded
            .filter { it.second >= keepThreshold }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    private fun isShortLatin(q: String) =
        q.length <= 2 && q.all { it in 'a'..'z' || it in '0'..'9' }

    private fun grade(q: String, item: MarketSkill): Int {
        val shortLatin = isShortLatin(q)
        return when {
            item.displayName.lowercase().contains(q) -> 3
            shortLatin -> if (slugTokens(item.slug).any { it == q }) 2 else 0
            slugTokens(item.slug).any { it == q || it.startsWith(q) } ||
                item.slug.lowercase().contains(q) -> 2
            item.description.lowercase().contains(q) -> 1
            else -> 0
        }
    }

    private fun slugTokens(slug: String): List<String> =
        slug.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
}
