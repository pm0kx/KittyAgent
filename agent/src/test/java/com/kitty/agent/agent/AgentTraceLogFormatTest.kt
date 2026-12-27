package com.kitty.agent.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 日志格式回归测试：网络数据截断 + 换行等控制字符压平为单行。 */
class AgentTraceLogFormatTest {

    @Test
    fun `oneLine flattens all control characters`() {
        val raw = "第一行\r\n第二行\t第三行\u000B第四行\u000C第五行\u2028第六行"
        val out = AgentTrace.oneLine(raw)
        assertEquals("第一行 第二行 第三行 第四行 第五行 第六行", out)
        assertFalse(out.contains('\n'))
        assertFalse(out.contains('\r'))
        assertFalse(out.contains('\t'))
    }

    @Test
    fun `oneLine collapses repeated spaces and trims`() {
        assertEquals("a b c", AgentTrace.oneLine("  a   \n  b\t\tc  "))
    }

    @Test
    fun `preview caps network data at 255 chars after flattening`() {
        val long = "x".repeat(1000)
        assertEquals(255, AgentTrace.preview(long).length)
        val withNewlines = "abc\n" + "y".repeat(400)
        val out = AgentTrace.preview(withNewlines)
        assertEquals(255, out.length)
        assertTrue(out.startsWith("abc y"))
        assertFalse(out.contains('\n'))
    }

    @Test
    fun `preview keeps short text intact`() {
        assertEquals("短文本", AgentTrace.preview("短文本"))
        assertEquals("", AgentTrace.preview(""))
    }

    @Test
    fun `network result tools cover web search and web fetch`() {
        assertTrue("web_search" in AgentTrace.NETWORK_RESULT_TOOLS)
        assertTrue("web_fetch" in AgentTrace.NETWORK_RESULT_TOOLS)
        assertEquals(255, AgentTrace.NETWORK_LOG_PREVIEW_CHARS)
    }
}
