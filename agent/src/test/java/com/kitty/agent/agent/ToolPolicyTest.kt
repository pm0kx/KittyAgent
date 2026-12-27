package com.kitty.agent.agent

import com.kitty.agent.agent.tool.AgentTool
import com.kitty.agent.agent.tool.ToolContext
import com.kitty.agent.agent.tool.ToolPolicy
import com.kitty.agent.agent.tool.ToolResult
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPolicyTest {

    private class FakeTool(
        override val name: String,
        override val mutating: Boolean,
    ) : AgentTool {
        override val description: String = "测试工具"
        override val parameters: JsonObject = JsonObject(emptyMap())

        override suspend fun execute(arguments: JsonObject, ctx: ToolContext): ToolResult =
            ToolResult("ok")
    }

    private val readTool = FakeTool("read_file", mutating = false)
    private val writeTool = FakeTool("write_file", mutating = true)

    @Test
    fun actionModeAllowsMutatingTools() {
        assertTrue(ToolPolicy.allows(writeTool, AgentSettings(permissionMode = PermissionMode.ASK)))
        assertTrue(ToolPolicy.allows(writeTool, AgentSettings(permissionMode = PermissionMode.AUTO)))
        assertNull(ToolPolicy.blockedReason(writeTool, AgentSettings()))
    }

    @Test
    fun readOnlyModeRejectsMutatingTools() {
        val settings = AgentSettings(permissionMode = PermissionMode.READ_ONLY)
        val reason = ToolPolicy.blockedReason(writeTool, settings)
        assertTrue(reason != null && reason.contains("只读"))
        assertFalse(ToolPolicy.allows(writeTool, settings))
        assertTrue(ToolPolicy.allows(readTool, settings))
    }

    @Test
    fun planModeRejectsMutatingTools() {
        val settings = AgentSettings(agentMode = AgentMode.PLAN, permissionMode = PermissionMode.AUTO)
        val reason = ToolPolicy.blockedReason(writeTool, settings)
        assertTrue(reason != null && reason.contains("Plan"))
        assertFalse(ToolPolicy.allows(writeTool, settings))
        assertTrue(ToolPolicy.allows(readTool, settings))
    }

    @Test
    fun planModeTakesPrecedenceOverReadOnly() {
        val settings = AgentSettings(agentMode = AgentMode.PLAN, permissionMode = PermissionMode.READ_ONLY)
        assertTrue(ToolPolicy.blockedReason(writeTool, settings)!!.contains("Plan"))
    }

    @Test
    fun saveMemoryToolIsLocked() {
        assertTrue(ToolPolicy.isLocked("save_memory"))
    }
}
