package com.kitty.agent.agent.tool

import com.kitty.agent.agent.AgentEvent
import com.kitty.agent.agent.AgentSessionContext
import com.kitty.agent.agent.AgentSettings
import com.kitty.agent.agent.HistoryArchiveEntry
import com.kitty.agent.agent.MemoryEntry
import com.kitty.agent.agent.MemoryStore
import com.kitty.agent.agent.context.evictedMessages
import com.kitty.agent.agent.llm.ChatMessage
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

class HistoryRecallToolTest {
    @get:Rule val temp = TemporaryFolder()

    private class ArchiveStore : MemoryStore {
        val archive = mutableListOf<HistoryArchiveEntry>()
        override fun saveCheckpoint(sessionId: String, checkpointId: String, nodePath: String, dataJson: String) = Unit
        override fun latestCheckpoint(sessionId: String): com.kitty.agent.agent.MemoryCheckpoint? = null
        override fun clearCheckpoints(sessionId: String) = Unit
        override fun listMemory(namespace: String): List<MemoryEntry> = emptyList()
        override fun searchMemory(namespace: String, keyword: String, limit: Int): List<MemoryEntry> = emptyList()
        override fun addMemory(namespace: String, text: String): String = ""
        override fun archiveHistory(sessionId: String, entries: List<HistoryArchiveEntry>) {
            entries.forEach { archive.add(it.copy(sessionId = sessionId)) }
        }
        override fun searchHistoryArchive(
            sessionId: String,
            keyword: String,
            limit: Int,
        ): List<HistoryArchiveEntry> = archive
            .filter { it.sessionId == sessionId && it.text.contains(keyword, ignoreCase = true) }
            .take(limit)
        override fun historyArchiveCount(sessionId: String): Int =
            archive.count { it.sessionId == sessionId }
        override fun clearHistoryArchive(sessionId: String) {
            archive.removeAll { it.sessionId == sessionId }
        }
    }

    private fun context(store: MemoryStore?, sessionId: String = "s1"): ToolContext {
        val root = temp.newFolder()
        return ToolContext(
            workspace = Workspace("w", "W", WorkspaceKind.LOCAL, root.absolutePath),
            vfs = LocalFileSystem(root),
            shell = null,
            jobs = null,
            web = WebTools(),
            settings = AgentSettings(),
            session = AgentSessionContext(sessionId),
            mcp = null,
            approval = object : ApprovalHandler {
                override suspend fun request(request: ApprovalRequest) = ApprovalDecision.ALLOW_ONCE
            },
            events = { _: AgentEvent -> Unit },
            memory = store,
        )
    }

    @Test
    fun recallsOnlyCurrentSessionArchive() = runBlocking {
        val store = ArchiveStore()
        store.archiveHistory("s1", listOf(
            HistoryArchiveEntry(role = "user", text = "约定：输出一律用中文，且不要加 emoji"),
            HistoryArchiveEntry(role = "assistant", text = "好的，已记录中文输出约定"),
        ))
        store.archiveHistory("s2", listOf(HistoryArchiveEntry(role = "user", text = "另一会话的中文约定")))

        val tool = HistoryRecallTool()
        assertFalse(tool.mutating)
        val res = tool.execute(
            JsonObject(mapOf("query" to JsonPrimitive("中文"))),
            context(store, "s1"),
        )
        assertFalse(res.isError)
        assertTrue(res.content.contains("约定：输出一律用中文"))
        assertFalse(res.content.contains("另一会话"))
        assertEquals(2, store.historyArchiveCount("s1"))
    }

    @Test
    fun missingQueryAndMissingStoreReturnErrors() = runBlocking {
        val tool = HistoryRecallTool()
        assertTrue(tool.execute(JsonObject(mapOf("query" to JsonPrimitive(""))), context(ArchiveStore())).isError)
        assertTrue(tool.execute(JsonObject(mapOf("query" to JsonPrimitive("abc"))), context(null)).isError)
    }

    @Test
    fun noMatchReturnsFriendlyMessage() = runBlocking {
        val res = HistoryRecallTool().execute(
            JsonObject(mapOf("query" to JsonPrimitive("不存在的词"))),
            context(ArchiveStore()),
        )
        assertFalse(res.isError)
        assertTrue(res.content.contains("No archived history"))
    }

    @Test
    fun evictedMessagesExcludesKeptRecentOriginals() {
        val before = listOf(
            ChatMessage.user("user constraint alpha"),
            ChatMessage.assistant("decision beta"),
            ChatMessage.user("recent keep 1"),
            ChatMessage.assistant("recent keep 2"),
        )
        val after = listOf(
            ChatMessage.system("TL;DR: alpha + beta"),
            ChatMessage.user("recent keep 1"),
            ChatMessage.assistant("recent keep 2"),
        )
        val evicted = evictedMessages(before, after)
        assertEquals(listOf("user constraint alpha", "decision beta"), evicted.map { it.plainText() })
    }
}
