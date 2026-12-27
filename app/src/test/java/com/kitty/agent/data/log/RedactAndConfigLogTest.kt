package com.kitty.agent.data.log

import com.kitty.agent.data.AppSettings
import com.kitty.agent.data.ModelProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 脱敏规则与配置变化日志的回归测试。
 * 确保各类敏感信息不落明文，且普通文本不被误伤。
 */
class RedactAndConfigLogTest {

    @Test
    fun `redact masks sk keys`() {
        val out = AppLogger.redact("key=sk-abcd1234efgh5678")
        assertFalse(out.contains("abcd1234"))
        assertTrue(out.contains("<redacted>"))
    }

    @Test
    fun `redact masks api key assignments`() {
        val out = AppLogger.redact("apiKey: abcdef123456")
        assertFalse(out.contains("abcdef123456"))
        assertTrue(out.contains("<redacted>"))
    }

    @Test
    fun `redact masks password assignments`() {
        listOf("password=MySecret123", "passwd: MySecret123", "pwd = MySecret123").forEach { input ->
            val out = AppLogger.redact(input)
            assertFalse("should hide secret in: $input -> $out", out.contains("MySecret123"))
        }
    }

    @Test
    fun `redact masks phone numbers`() {
        val out = AppLogger.redact("contact 13812345678 or 19900001111")
        assertEquals("contact <phone> or <phone>", out)
    }

    @Test
    fun `redact masks id card numbers`() {
        val out = AppLogger.redact("id 110101199001011234 end")
        assertTrue(out.contains("<idcard>"))
        assertFalse(out.contains("110101199001011234"))
    }

    @Test
    fun `redact masks bearer and url query tokens`() {
        assertFalse(AppLogger.redact("Authorization: Bearer abcdefghijkl").contains("abcdefghijkl"))
        assertFalse(AppLogger.redact("https://x.com/api?api_key=secretvalue123").contains("secretvalue123"))
    }

    @Test
    fun `redact does not mangle ordinary text`() {
        assertEquals("温度 0.7，迭代 40 次，窗口 64000", AppLogger.redact("温度 0.7，迭代 40 次，窗口 64000"))
        assertEquals("deepseek-flash", AppLogger.redact("deepseek-flash"))
    }

    @Test
    fun `config diff records changed fields`() {
        val old = AppSettings(temperature = 0.7, searchEngine = "deepseek", contextWindow = 64000)
        val new = old.copy(temperature = 0.2, searchEngine = "baidu")
        val changes = ConfigChangeLog.describe(old, new)
        assertTrue(changes.any { it.startsWith("temperature:") })
        assertTrue(changes.any { it.startsWith("searchEngine:") })
        assertFalse(changes.any { it.startsWith("contextWindow:") })
    }

    @Test
    fun `config diff hides api keys in clear text`() {
        val old = AppSettings(apiKey = "sk-oldsecret1111", searchApiKey = "oldkey2222")
        val new = old.copy(apiKey = "sk-newsecret3333", searchApiKey = "newkey4444")
        val changes = ConfigChangeLog.describe(old, new)
        val joined = changes.joinToString(" ")
        assertFalse(joined.contains("oldsecret"))
        assertFalse(joined.contains("newsecret"))
        assertFalse(joined.contains("oldkey"))
        assertFalse(joined.contains("newkey"))
        assertTrue(changes.any { it.startsWith("apiKey: 已设置 → 已设置") })
    }

    @Test
    fun `config diff hides provider api keys`() {
        val p1 = ModelProvider(id = "1", name = "DeepSeek", baseUrl = "https://api.deepseek.com/v1", apiKey = "sk-secretprovider9999")
        val p2 = p1.copy(apiKey = "sk-secretprovider8888")
        val changes = ConfigChangeLog.describe(
            AppSettings(providers = listOf(p1)),
            AppSettings(providers = listOf(p2)),
        )
        val joined = changes.joinToString(" ")
        assertFalse(joined.contains("secretprovider"))
        assertTrue(changes.any { it.contains("apiKey") })
    }

    @Test
    fun `config diff reports no changes for identical settings`() {
        val s = AppSettings()
        assertTrue(ConfigChangeLog.describe(s, s).isEmpty())
    }

    @Test
    fun `config diff logs search engine add and remove without plaintext keys`() {
        val old = AppSettings(engineKeys = mapOf("google" to "gkey12345678"))
        val new = old.copy(engineKeys = mapOf("google" to "gkey12345678", "deepseek" to "dkey87654321"))
        val changes = ConfigChangeLog.describe(old, new)
        val joined = changes.joinToString(" ")
        assertTrue(changes.any { it.contains("搜索引擎: 新增 deepseek") && it.contains("Key已设置") })
        assertFalse(joined.contains("gkey12345678"))
        assertFalse(joined.contains("dkey87654321"))
        val removed = new.copy(engineKeys = mapOf("deepseek" to "dkey87654321"))
        val r = ConfigChangeLog.describe(new, removed)
        assertTrue(r.any { it.contains("搜索引擎: 移除 google") })
    }
}
