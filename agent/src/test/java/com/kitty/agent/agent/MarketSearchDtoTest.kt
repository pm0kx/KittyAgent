package com.kitty.agent.agent

import com.kitty.agent.agent.skill.market.ClawHubSearchResp
import com.kitty.agent.agent.skill.market.MarketHttp
import com.kitty.agent.agent.skill.market.SkillHubSearchResp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 校验两个市场专用搜索端点的响应 DTO 能正确解析真实字段，防止字段错位导致搜不到。 */
class MarketSearchDtoTest {

    @Test
    fun skillHubSearchResponseMapsSemanticFields() {
        val json = """
            {
              "count": 10,
              "items": [
                {
                  "slug": "pdf-extract",
                  "displayName": "Pdf Extract",
                  "summary": "从PDF文件中提取文本",
                  "description_zh": "中文描述",
                  "iconUrl": "https://example.com/icon.png",
                  "version": "1.0.0",
                  "downloads": 151359,
                  "installs": 8975,
                  "finalScore": 0.0969
                }
              ]
            }
        """.trimIndent()
        val resp = MarketHttp.json.decodeFromString(SkillHubSearchResp.serializer(), json)
        assertEquals(10, resp.count)
        assertEquals(1, resp.items.size)
        val item = resp.items.first()
        assertEquals("pdf-extract", item.slug)
        assertEquals("Pdf Extract", item.displayName)
        assertEquals("中文描述", item.description_zh)
        assertEquals("从PDF文件中提取文本", item.summary)
        assertEquals(151359L, item.downloads)
    }

    @Test
    fun clawHubSearchResponseMapsNativeSkill() {
        val json = """
            {
              "results": [
                {
                  "displayName": "Pdf",
                  "downloads": 53900,
                  "native": {
                    "ownerHandle": "awspace",
                    "skill": {
                      "slug": "pdf",
                      "displayName": "Pdf",
                      "summary": "Comprehensive PDF manipulation toolkit",
                      "stats": {"downloads": 53900, "installs": 120, "stars": 3}
                    }
                  }
                }
              ]
            }
        """.trimIndent()
        val resp = MarketHttp.json.decodeFromString(ClawHubSearchResp.serializer(), json)
        assertEquals(1, resp.results.size)
        val hit = resp.results.first()
        assertEquals("awspace", hit.native?.ownerHandle)
        assertEquals("pdf", hit.native?.skill?.slug)
        assertEquals(53900L, hit.native?.skill?.stats?.downloads)
        assertNull(hit.native?.skill?.latestVersion)
        assertNotNull(hit.native?.skill?.summary)
    }
}
