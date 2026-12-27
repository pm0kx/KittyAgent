package com.kitty.agent.agent

import com.kitty.agent.agent.skill.market.MarketSearchRelevance
import com.kitty.agent.agent.skill.market.MarketSkill
import com.kitty.agent.agent.skill.market.MarketSource
import com.kitty.agent.agent.skill.market.SecurityHint
import com.kitty.agent.agent.skill.market.SecurityLevel
import org.junit.Assert.assertEquals
import org.junit.Test

/** 搜索结果相关性守门：短词不得混入仅靠 slug 子串误命中的无关高下载量条目。 */
class MarketSearchRelevanceTest {

    private fun skill(name: String, slug: String, desc: String = "") = MarketSkill(
        id = slug,
        provider = MarketSource.SKILLHUB,
        slug = slug,
        ownerHandle = null,
        namespace = null,
        displayName = name,
        description = desc,
        version = "",
        iconUrl = null,
        downloads = 0,
        installs = 0,
        rating = 0,
        category = null,
        needsApiKey = false,
        securityHint = SecurityHint(SecurityLevel.UNKNOWN),
        installRef = com.kitty.agent.agent.skill.market.InstallRef(""),
    )

    @Test
    fun shortLatinWordDropsSlugSubstringNoise() {
        val radar = skill("草原畜牧业配套建设招投标商机雷达", "grassland-livestock-supporting-construction-tender-radar")
        val grain = skill("粮食质量检测招投标商机雷达", "grain-quality-detection-radar")
        val grandet = skill("Grandet API 比价", "grandet-api-price")
        val grCore = skill("Gr Core", "gr-core")
        val grill = skill("Grill Me", "grill-me-ytang")

        val result = MarketSearchRelevance.filter("gr", listOf(radar, grain, grandet, grCore, grill))
        // 招投标雷达 slug 仅含 grassland/grain 子串，大小写不敏感也不等于独立 token "gr"，应剔除；
        // Grandet API 名称以 "Grandet" 含 "gr" 子串，属展示名命中，保留。
        assertEquals(listOf(grandet, grCore, grill), result)
    }

    @Test
    fun nameMatchRanksAboveSlugOnlyMatch() {
        val slugOnly = skill("增长工具集", "gr-core-toolkit")
        val nameMatch = skill("Grill With Docs", "grill-docs")
        val result = MarketSearchRelevance.filter("gr", listOf(slugOnly, nameMatch))
        // "gr-core-toolkit" token 精确等于 gr -> grade 2；"Grill With Docs" 名称含 gr -> grade 3
        assertEquals(listOf(nameMatch, slugOnly), result)
    }

    @Test
    fun descriptionMatchKeptWhenNoStrongerHit() {
        val descHit = skill("办公助手", "office-helper", "支持 pdf 解析能力")
        val none = skill("天气查询", "weather-query", "查询天气预报")
        val result = MarketSearchRelevance.filter("pdf", listOf(descHit, none))
        assertEquals(listOf(descHit), result)
    }

    @Test
    fun shortLatinWordIgnoresDescriptionSubstringNoise() {
        // "gr" 是超短词，描述里的 program / group 等子串不应造成误命中
        val descNoise = skill("编程助手", "coding-helper", "program and group utilities")
        val nameHit = skill("Gr Core", "gr-core")
        val result = MarketSearchRelevance.filter("gr", listOf(descNoise, nameHit))
        assertEquals(listOf(nameHit), result)
    }

    @Test
    fun noLiteralHitKeepsServerSemanticResults() {
        val weatherEn = skill("Weather Forecast", "weather-forecast", "hourly forecast")
        val result = MarketSearchRelevance.filter("天气", listOf(weatherEn))
        // 全无字面命中时不过滤，避免误杀中英文同义词语义搜索
        assertEquals(listOf(weatherEn), result)
    }

    @Test
    fun shortLatinWordWithOnlyNoiseReturnsEmpty() {
        val radar = skill("草原畜牧业配套建设招投标商机雷达", "grassland-livestock-supporting-construction-tender-radar")
        val grain = skill("粮食质量检测招投标商机雷达", "grain-quality-detection-radar")
        val result = MarketSearchRelevance.filter("gr", listOf(radar, grain))
        assertEquals(emptyList<MarketSkill>(), result)
    }

    @Test
    fun blankOrEmptyQueryPassThrough() {
        val items = listOf(skill("A", "a"), skill("B", "b"))
        assertEquals(items, MarketSearchRelevance.filter("  ", items))
        assertEquals(emptyList<MarketSkill>(), MarketSearchRelevance.filter("pdf", emptyList()))
    }
}
