package com.kitty.agent.agent.tool

import com.kitty.agent.agent.MemoryEntry
import com.kitty.agent.agent.MemoryStore
import com.kitty.agent.agent.AgentSettings
import com.kitty.agent.agent.AgentSessionContext
import com.kitty.agent.agent.AgentEvent
import com.kitty.agent.agent.workspace.LocalFileSystem
import com.kitty.agent.agent.workspace.Workspace
import com.kitty.agent.agent.workspace.WorkspaceKind
import com.kitty.agent.agent.web.WebTools
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SaveMemoryToolTest {
    @get:Rule val temp = TemporaryFolder()

    private class InMemoryStore : MemoryStore {
        val docs = mutableListOf<MemoryEntry>()
        override fun saveCheckpoint(sessionId: String, checkpointId: String, nodePath: String, dataJson: String) = Unit
        override fun latestCheckpoint(sessionId: String): com.kitty.agent.agent.MemoryCheckpoint? = null
        override fun clearCheckpoints(sessionId: String) = Unit
        override fun listMemory(namespace: String): List<MemoryEntry> = docs
        override fun searchMemory(namespace: String, keyword: String, limit: Int): List<MemoryEntry> =
            docs.filter { keyword in it.text }.take(limit)
        override fun addMemory(namespace: String, text: String): String {
            val id = "mem_${docs.size}"
            docs.add(MemoryEntry(id, namespace, text))
            return id
        }

        var lastKey: String = ""
        var overwritten: Boolean = false

        override fun writeMemory(
            namespace: String,
            text: String,
            title: String,
            group: String,
            tags: List<String>,
            kind: String,
            key: String,
            source: com.kitty.agent.agent.memory.MemorySource,
            arbitrationApproved: Boolean,
        ): com.kitty.agent.agent.MemoryWriteOutcome {
            lastKey = key
            val id = addMemory(namespace, text)
            docs[docs.size - 1] = docs.last().copy(title = title, group = group, tags = tags, kind = kind, key = key)
            return com.kitty.agent.agent.MemoryWriteOutcome(id, overwritten)
        }
    }

    private fun context(store: MemoryStore): ToolContext {
        val root = temp.newFolder()
        val vfs = LocalFileSystem(root)
        return ToolContext(
            workspace = Workspace("w", "W", WorkspaceKind.LOCAL, root.absolutePath),
            vfs = vfs,
            shell = null,
            jobs = null,
            web = WebTools(),
            settings = AgentSettings(),
            session = AgentSessionContext("s"),
            mcp = null,
            approval = object : ApprovalHandler {
                override suspend fun request(request: ApprovalRequest) = ApprovalDecision.ALLOW_ONCE
            },
            events = { _: AgentEvent -> Unit },
            memory = store,
        )
    }

    @Test
    fun savesMemoryWithSafeNamespace() = runBlocking {
        val store = InMemoryStore()
        val tool = SaveMemoryTool()
        assertTrue(tool.mutating)
        val res = tool.execute(
            JsonObject(mapOf("text" to JsonPrimitive("以后所有代码注释都用英文"), "namespace" to JsonPrimitive("bad/ns"))),
            context(store),
        )
        assertFalse(res.isError)
        assertEquals(1, store.docs.size)
        assertEquals(MemoryStore.DEFAULT_NAMESPACE, store.docs[0].namespace)
    }

    @Test
    fun rejectsTooShortText() = runBlocking {
        val store = InMemoryStore()
        val res = SaveMemoryTool().execute(JsonObject(mapOf("text" to JsonPrimitive("hi"))), context(store))
        assertTrue(res.isError)
        assertTrue(store.docs.isEmpty())
    }

    @Test
    fun forwardsProfileKeyToStore() = runBlocking {
        val store = InMemoryStore()
        val res = SaveMemoryTool().execute(
            JsonObject(
                mapOf(
                    "text" to JsonPrimitive("现在住在上海"),
                    "key" to JsonPrimitive("current_city"),
                    "kind" to JsonPrimitive("semantic"),
                ),
            ),
            context(store),
        )
        assertFalse(res.isError)
        assertEquals("current_city", store.lastKey)
        assertEquals("current_city", store.docs[0].key)
    }

    @Test
    fun blockedInPlanMode() {
        val tool = SaveMemoryTool()
        assertTrue(ToolPolicy.blockedReason(tool, AgentSettings(agentMode = com.kitty.agent.agent.AgentMode.PLAN)) != null)
    }
}
