package com.kitty.agent.agent.skill.market

import kotlinx.serialization.Serializable
import java.net.URLEncoder

/**
 * ClawHub Adapter：搜索走专用端点 /api/v1/search?q=（results[]，真实关键词检索），
 * 榜单走 /api/v1/skills（items[]），详情 /api/v1/skills/{slug}。
 * 下载必须带 ownerHandle 消歧，否则 409；下载物可能是 zip 或 GitHub JSON 描述符（管家层处理）。
 */
class ClawHubAdapter : MarketAdapter {
    override val source = MarketSource.CLAWHUB

    /**
     * 旧的 /api/v1/skills?q= 会忽略 q 参数、永远返回热门榜，导致搜不到或结果无关。
     * 专用搜索端点 /api/v1/search?q= 返回 results[]，关键词命中结果，字段嵌在 native.skill 下。
     */
    override suspend fun search(query: String, page: Int, pageSize: Int): Result<List<MarketSkill>> =
        runCatching {
            if (query.isBlank()) return@runCatching trending(page, pageSize).getOrThrow()
            val url = "$BASE/api/v1/search?q=${URLEncoder.encode(query.trim(), "UTF-8")}&limit=$pageSize"
            val resp = MarketHttp.getJson(url, ClawHubSearchResp.serializer())
            resp.results.mapNotNull { it.toMarketSkill() }
        }

    override suspend fun trending(page: Int, pageSize: Int): Result<List<MarketSkill>> =
        runCatching {
            val url = "$BASE/api/v1/skills?limit=$pageSize&sort=downloads"
            val resp = MarketHttp.getJson(url, ClawHubListResp.serializer())
            (resp.items ?: emptyList()).map { it.toMarketSkill() }
        }

    override suspend fun detail(skill: MarketSkill): Result<MarketSkillDetail> = runCatching {
        val resp = MarketHttp.getJson(
            "$BASE/api/v1/skills/${URLEncoder.encode(skill.slug, "UTF-8")}",
            ClawHubDetailResp.serializer(),
        )
        // /verify?tag=latest 返回 ok=true 才干净；失败按 UNKNOWN 处理，不阻断详情展示。
        val verified = runCatching {
            MarketHttp.getJson(
                "$BASE/api/v1/skills/${URLEncoder.encode(skill.slug, "UTF-8")}/verify?tag=latest",
                ClawHubVerifyResp.serializer(),
            ).ok == true
        }.getOrDefault(false)
        val hint = SecurityHint(
            level = if (verified) SecurityLevel.SAFE else SecurityLevel.UNKNOWN,
            details = listOf(if (verified) "verify: ok" else "verify: 未通过或未验证"),
        )
        MarketSkillDetail(
            skill = skill.copy(
                version = resp.latestVersion?.version?.takeIf { it.isNotBlank() } ?: skill.version,
                securityHint = hint,
            ),
            changelog = resp.latestVersion?.changelog,
            securityHint = hint,
            files = null,
        )
    }

    override fun buildInstallRef(skill: MarketSkill): InstallRef = InstallRef(
        downloadUrl = "$BASE/api/v1/download?slug=${URLEncoder.encode(skill.slug, "UTF-8")}" +
            "&ownerHandle=${URLEncoder.encode(skill.ownerHandle.orEmpty(), "UTF-8")}",
        followRedirect = true,
        version = skill.version.takeIf { it.isNotBlank() },
    )

    private fun ClawHubItem.toMarketSkill() = MarketSkill(
        id = "clawhub:${slug}@${ownerHandle.orEmpty()}",
        provider = source,
        slug = slug,
        ownerHandle = ownerHandle,
        namespace = null,
        displayName = displayName,
        description = summary.orEmpty(),
        version = latestVersion?.version?.takeIf { it.isNotBlank() }
            ?: tags?.get("latest").orEmpty(),
        iconUrl = null,
        downloads = stats?.downloads ?: 0,
        installs = stats?.installs ?: 0,
        rating = stats?.stars ?: 0,
        category = categories?.firstOrNull(),
        needsApiKey = false,
        securityHint = SecurityHint(SecurityLevel.UNKNOWN),
        installRef = InstallRef("", true),
    )

    /** search 结果的 native.skill 映射到统一 DTO；版本号留空由 detail 补齐。 */
    private fun ClawHubSearchItem.toMarketSkill(): MarketSkill? {
        val native = native ?: return null
        val sk = native.skill ?: return null
        val item = sk.copy(
            slug = sk.slug.ifBlank { displayName },
            ownerHandle = native.ownerHandle ?: sk.ownerHandle,
            displayName = sk.displayName.ifBlank { displayName },
            stats = sk.stats ?: ClawHubStats(downloads = downloads),
            // search 结果没有 latestVersion，tags["latest"] 是版本 ID 而非版本号，交由 detail 补齐
            tags = null,
        )
        return item.toMarketSkill()
    }

    companion object {
        private const val BASE = "https://clawhub.ai"
    }
}

// ---- ClawHub DTO ----
@Serializable
data class ClawHubSearchResp(val results: List<ClawHubSearchItem> = emptyList())

@Serializable
data class ClawHubSearchItem(
    val displayName: String = "",
    val downloads: Long = 0,
    val native: ClawHubSearchNative? = null,
)

@Serializable
data class ClawHubSearchNative(
    val ownerHandle: String? = null,
    val skill: ClawHubItem? = null,
)

@Serializable
data class ClawHubListResp(val items: List<ClawHubItem>? = null)

@Serializable
data class ClawHubItem(
    val slug: String = "",
    val ownerHandle: String? = null,
    val displayName: String = "",
    val summary: String? = null,
    val categories: List<String>? = null,
    val tags: Map<String, String>? = null,
    val stats: ClawHubStats? = null,
    val latestVersion: ClawHubVersion? = null,
)

@Serializable
data class ClawHubStats(
    val downloads: Long = 0,
    val installs: Long = 0,
    val stars: Long = 0,
)

@Serializable
data class ClawHubVersion(val version: String? = null, val changelog: String? = null)

@Serializable
data class ClawHubDetailResp(
    val skill: ClawHubItem? = null,
    val latestVersion: ClawHubVersion? = null,
)

@Serializable
data class ClawHubVerifyResp(val ok: Boolean? = null)
