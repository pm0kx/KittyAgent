package com.kitty.agent.agent

import com.kitty.agent.agent.llm.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P2：稳定 system 前缀与硬预算尾部提示的单测。 */
class PromptBuilderStabilityTest {

    private val settings = AgentSettings(
        baseUrl = "https://api.deepseek.com/v1",
        apiKey = "test-key",
        model = "deepseek-flash",
    )
    private val workspace = WorkspaceInfo(
        id = "ws_test",
        name = "test-workspace",
        kind = "local",
        location = "/workspace/test",
        shellBackend = "toybox",
        shellAvailable = true,
    )

    @Test
    fun stablePrefixIsByteIdenticalAcrossRounds() {
        val stableA = PromptBuilder.buildStable(settings, workspace, depth = 0)
        val stableB = PromptBuilder.buildStable(settings, workspace, depth = 0)
        assertEquals(stableA, stableB)
        assertFalse(stableA.contains("- Time:"))
        assertFalse(stableA.contains("## Current Todo List"))
        assertFalse(stableA.contains("## Long-term Memory"))

        val dynamicA = PromptBuilder.buildDynamic(
            settings = settings,
            workspace = workspace,
            todos = listOf(TodoItem("step 1", "in_progress")),
            projectRules = null,
            mcpSummary = emptyList(),
            depth = 0,
            memoryContext = "note A",
        )
        val dynamicB = PromptBuilder.buildDynamic(
            settings = settings,
            workspace = workspace,
            todos = listOf(TodoItem("step 1", "completed")),
            projectRules = null,
            mcpSummary = emptyList(),
            depth = 0,
            memoryContext = "note B",
        )
        assertTrue(dynamicA != dynamicB)
        assertTrue(dynamicA.contains("- Time:"))

        // 完整 system 中稳定前缀严格位于动态段之前。
        val full = stableA + "\n" + dynamicA
        assertTrue(full.startsWith(stableA))
        assertTrue(full.indexOf("## Runtime Context") > full.indexOf("## Creating Skills"))
    }

    @Test
    fun hardBudgetReturnsNoticeAndRemovedMessagesWithoutRewritingStructure() {
        val messages = buildList {
            repeat(9) { add(ChatMessage.user("old message $it " + "x".repeat(6000))) }
            add(ChatMessage.user("latest user instruction"))
        }
        val result = enforceHardBudget(messages, "system", emptyList(), 8_000)
        assertTrue(result.removed > 0)
        assertTrue(result.removedMessages.isNotEmpty())
        assertTrue(result.removedMessages.first().plainText().contains("old message 0"))
        // S2⑤：提示文本放 result.notice，不再自行改写消息结构。
        assertTrue(result.notice.orEmpty().contains("[系统·上下文裁剪]"))
        assertFalse(result.messages.any { it.plainText().contains("[系统·上下文裁剪]") })
        assertEquals("user", result.messages.last().role)
        assertTrue(result.messages.last().plainText().startsWith("latest user instruction"))
        // 保留的消息数量不超过原数量，丢弃的不重复出现在结果中。
        assertTrue(result.messages.size < messages.size)
        assertFalse(result.messages.any { it.plainText().contains("old message 0") })
    }

    @Test
    fun hardBudgetNoticeIsSeparateWhenLastMessageIsTool() {
        val messages = buildList {
            repeat(8) { add(ChatMessage.user("old message $it " + "x".repeat(6000))) }
            add(ChatMessage.tool("call_1", "read_file", "tool output " + "y".repeat(6000)))
        }
        val result = enforceHardBudget(messages, "system", emptyList(), 8_000)
        assertTrue(result.removed > 0)
        // 末条消息结构不变（tool），提示在 notice 字段里等待并入尾部动态段。
        assertEquals("tool", result.messages.last().role)
        assertTrue(result.notice.orEmpty().contains("[系统·上下文裁剪]"))
        assertFalse(result.messages.any { it.plainText().contains("[系统·上下文裁剪]") })
    }
}
