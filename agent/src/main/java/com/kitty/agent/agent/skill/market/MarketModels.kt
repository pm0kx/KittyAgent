package com.kitty.agent.agent.skill.market

/**
 * 技能市场统一数据模型（UI 与安装管线只认这些结构）。
 *
 * 设计目标：新增市场 = 新增一个 Adapter，UI 与安装管线零改动。
 * 平台差异（字段命名、分页、消歧、302 重定向）全部封在 Adapter 内部。
 */

enum class MarketSource(val label: String) {
    SKILLHUB("SkillHub"),
    CLAWHUB("ClawHub"),
}

enum class SecurityLevel { SAFE, SUSPICIOUS, MIXED, UNKNOWN }

data class SecurityHint(
    val level: SecurityLevel = SecurityLevel.UNKNOWN,
    val reportUrls: List<String> = emptyList(),
    /** 各平台报告的原始说明，供详情页展示「存在分歧」原因。 */
    val details: List<String> = emptyList(),
)

data class InstallRef(
    val downloadUrl: String,
    val followRedirect: Boolean = true,
    val version: String? = null,
)

data class MarketSkill(
    val id: String,
    val provider: MarketSource,
    val slug: String,
    val ownerHandle: String?,
    val namespace: String?,
    val displayName: String,
    val description: String,
    val version: String,
    val iconUrl: String?,
    val downloads: Long,
    val installs: Long,
    val rating: Long,
    val category: String?,
    val needsApiKey: Boolean,
    val securityHint: SecurityHint,
    /** 下载所需的全部参数，不暴露给 UI 展示层（仅传给安装管线）。 */
    val installRef: InstallRef,
)

data class MarketSkillDetail(
    val skill: MarketSkill,
    val changelog: String?,
    val securityHint: SecurityHint,
    val files: List<String>?,
)

/** 统一市场 Adapter：搜索 / 榜单 / 详情 / 构造下载引用。 */
interface MarketAdapter {
    val source: MarketSource

    suspend fun search(query: String, page: Int, pageSize: Int): Result<List<MarketSkill>>

    /** 搜索出口统一做字面相关性守门，新增 Adapter 自动继承；榜单不受影响。 */
    suspend fun searchRelevant(query: String, page: Int, pageSize: Int): Result<List<MarketSkill>> =
        search(query, page, pageSize).map { MarketSearchRelevance.filter(query, it) }

    suspend fun trending(page: Int, pageSize: Int): Result<List<MarketSkill>>

    suspend fun detail(skill: MarketSkill): Result<MarketSkillDetail>

    fun buildInstallRef(skill: MarketSkill): InstallRef
}

/** 安装管线向 UI 上报的阶段。 */
sealed interface InstallStage {
    object Resolving : InstallStage
    data class Downloading(val percent: Int) : InstallStage
    object Extracting : InstallStage
    object Scanning : InstallStage
    object Registering : InstallStage
    data class Done(val skillNames: List<String>) : InstallStage
    data class Failed(val reason: String) : InstallStage
}

/** 本地静态扫描结论。 */
data class ScanResult(
    val blocked: Boolean,
    val reason: String = "",
    val findings: List<String> = emptyList(),
)
