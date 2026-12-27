package com.kitty.agent.agent.skill.market

import kotlinx.serialization.Serializable
import java.net.URLEncoder

/**
 * SkillHub Adapter：搜索用新协议 /api/skills（code/data/skills，下划线字段），
 * 详情用旧协议 /api/v1/skills/{slug}（驼峰 latestVersion/securityReports）。
 * 下载 302 跳 COS，OkHttp 默认跟随。
 */
class SkillHubAdapter : MarketAdapter {
    override val source = MarketSource.SKILLHUB

    /**
     * 关键词搜索走语义检索端点 POST /api/skills/search（query 参数，按 finalScore 相关性排序）。
     * 旧的 GET /api/skills?keyword= 只是宽松过滤且被 sortBy=downloads 压制相关性，会搜不到或结果不相关。
     */
    override suspend fun search(query: String, page: Int, pageSize: Int): Result<List<MarketSkill>> =
        runCatching {
            if (query.isBlank()) return@runCatching trending(page, pageSize).getOrThrow()
            val body = MarketHttp.json.encodeToString(
                SkillHubSearchReq.serializer(),
                SkillHubSearchReq(query = query.trim(), page = page, pageSize = pageSize),
            )
            val resp = MarketHttp.postJson("$BASE/api/skills/search", body, SkillHubSearchResp.serializer())
            resp.items.map { it.toMarketSkill() }
        }

    override suspend fun trending(page: Int, pageSize: Int): Result<List<MarketSkill>> =
        runCatching {
            val url = "$BASE/api/skills?sortBy=downloads&order=desc&page=$page&pageSize=$pageSize"
            val resp = MarketHttp.getJson(url, SkillHubListResp.serializer())
            (resp.data?.skills ?: emptyList()).map { it.toMarketSkill() }
        }

    override suspend fun detail(skill: MarketSkill): Result<MarketSkillDetail> = runCatching {
        val resp = MarketHttp.getJson(
            "$BASE/api/v1/skills/${URLEncoder.encode(skill.slug, "UTF-8")}",
            SkillHubDetailResp.serializer(),
        )
        val hint = resp.securityReports.toSecurityHint()
        val detail = MarketSkillDetail(
            skill = skill.copy(
                version = resp.latestVersion?.version?.takeIf { it.isNotBlank() } ?: skill.version,
                securityHint = hint,
                ownerHandle = resp.namespace?.handle ?: skill.ownerHandle,
                namespace = resp.namespace?.canonicalName ?: skill.namespace,
            ),
            changelog = resp.latestVersion?.changelog,
            securityHint = hint,
            files = null,
        )
        detail
    }

    override fun buildInstallRef(skill: MarketSkill): InstallRef {
        val v = skill.version.takeIf { it.isNotBlank() }
        return InstallRef(
            downloadUrl = "$BASE/api/v1/download?slug=${URLEncoder.encode(skill.slug, "UTF-8")}" +
                (v?.let { "&version=${URLEncoder.encode(it, "UTF-8")}" } ?: ""),
            followRedirect = true,
            version = v,
        )
    }

    private fun SkillHubItem.toMarketSkill() = MarketSkill(
        id = "skillhub:${slug}@${namespace?.handle.orEmpty()}",
        provider = source,
        slug = slug,
        ownerHandle = namespace?.handle,
        namespace = namespace?.canonicalName,
        displayName = name.ifBlank { displayName.orEmpty() },
        description = description_zh?.takeIf { it.isNotBlank() }
            ?: description?.takeIf { it.isNotBlank() }
            ?: summary.orEmpty(),
        version = "",
        iconUrl = iconUrl,
        downloads = downloads ?: 0,
        installs = installs ?: 0,
        rating = 0,
        category = category,
        needsApiKey = labels?.get("requires_api_key") == "true",
        securityHint = SecurityHint(SecurityLevel.UNKNOWN),
        installRef = InstallRef("", true),
    )

    private fun Map<String, SkillHubSecReport>?.toSecurityHint(): SecurityHint {
        if (this.isNullOrEmpty()) return SecurityHint(SecurityLevel.UNKNOWN)
        val statuses = values.map { it.status.orEmpty() }
        val level = when {
            statuses.all { it.equals("benign", true) } -> SecurityLevel.SAFE
            statuses.all { it.equals("suspicious", true) || it.equals("malicious", true) } -> SecurityLevel.SUSPICIOUS
            else -> SecurityLevel.MIXED
        }
        return SecurityHint(
            level = level,
            reportUrls = values.mapNotNull { it.reportUrl },
            details = values.map { "${it.status ?: "unknown"}" },
        )
    }

    companion object {
        private const val BASE = "https://api.skillhub.cn"
    }
}

// ---- SkillHub DTO ----
@Serializable
data class SkillHubSearchReq(val query: String, val page: Int = 1, val pageSize: Int = 20)

@Serializable
data class SkillHubSearchResp(val count: Int = 0, val items: List<SkillHubItem> = emptyList())

@Serializable
data class SkillHubListResp(val code: Int = 0, val data: SkillHubListData? = null)

@Serializable
data class SkillHubListData(val total: Long = 0, val skills: List<SkillHubItem> = emptyList())

@Serializable
data class SkillHubItem(
    val slug: String = "",
    val name: String = "",
    val displayName: String? = null,
    val summary: String? = null,
    val description: String? = null,
    val description_zh: String? = null,
    val iconUrl: String? = null,
    val downloads: Long? = null,
    val installs: Long? = null,
    val category: String? = null,
    val labels: Map<String, String>? = null,
    val namespace: SkillHubNamespace? = null,
)

@Serializable
data class SkillHubNamespace(val handle: String? = null, val canonicalName: String? = null)

@Serializable
data class SkillHubDetailResp(
    val skill: SkillHubDetailSkill? = null,
    val latestVersion: SkillHubVersion? = null,
    val securityReports: Map<String, SkillHubSecReport>? = null,
    val namespace: SkillHubNamespace? = null,
)

@Serializable
data class SkillHubDetailSkill(
    val slug: String = "",
    val name: String = "",
    val description: String? = null,
    val description_zh: String? = null,
)

@Serializable
data class SkillHubVersion(val version: String? = null, val changelog: String? = null)

@Serializable
data class SkillHubSecReport(
    val status: String? = null,
    val statusText: String? = null,
    val reportUrl: String? = null,
)
