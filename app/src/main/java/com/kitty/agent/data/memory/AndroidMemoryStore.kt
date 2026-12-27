package com.kitty.agent.data.memory

import com.kitty.agent.agent.HistoryArchiveEntry
import com.kitty.agent.agent.MemoryCheckpoint
import com.kitty.agent.agent.MemoryEntry
import com.kitty.agent.agent.MemoryStore
import com.kitty.agent.agent.MemoryWriteOutcome

/**
 * [MemoryStore] 的 Android 适配实现，委托给 [AgentMemoryStore]（SQLiteOpenHelper）。
 * 使纯 JVM 的 agent 层无需依赖 Android，且主会话与子代理共享同一份持久化记忆。
 * v2：透传 Zorv AI 认知分型的结构化字段（title/group/tags/kind/updatedAt）。
 */
class AndroidMemoryStore(private val delegate: AgentMemoryStore) : MemoryStore {
    override fun saveCheckpoint(sessionId: String, checkpointId: String, nodePath: String, dataJson: String) {
        delegate.saveCheckpoint(sessionId, checkpointId, nodePath, dataJson)
    }

    override fun latestCheckpoint(sessionId: String): MemoryCheckpoint? =
        delegate.latestCheckpoint(sessionId)?.let {
            MemoryCheckpoint(it.checkpointId, it.nodePath, it.dataJson, it.createdAt)
        }

    override fun clearCheckpoints(sessionId: String) {
        delegate.clearCheckpoints(sessionId)
    }

    override fun listMemory(namespace: String): List<MemoryEntry> =
        delegate.listMemory(namespace).map { it.toEntry() }

    override fun searchMemory(namespace: String, keyword: String, limit: Int): List<MemoryEntry> =
        delegate.searchMemory(namespace, keyword, limit).map { it.toEntry() }

    override fun addMemory(namespace: String, text: String): String =
        delegate.addMemory(namespace, text)

    override fun addMemoryStructured(
        namespace: String,
        text: String,
        title: String,
        group: String,
        tags: List<String>,
        kind: String,
        key: String,
    ): String = delegate.addMemory(namespace, text, title = title, group = group, tags = tags, kind = kind, key = key)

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
    ): MemoryWriteOutcome = delegate.writeMemory(
        namespace, text, title = title, group = group, tags = tags, kind = kind, key = key,
        source = source, arbitrationApproved = arbitrationApproved,
    )

    override fun updateMemory(id: String, text: String): Boolean =
        delegate.updateMemory(id, text) > 0

    override fun deleteMemory(id: String): Boolean =
        delegate.deleteMemory(id) > 0

    override fun getMemory(id: String): MemoryEntry? =
        delegate.getMemory(id)?.toEntry()

    override fun archiveHistory(sessionId: String, entries: List<HistoryArchiveEntry>) =
        delegate.archiveHistory(sessionId, entries)

    override fun searchHistoryArchive(
        sessionId: String,
        keyword: String,
        limit: Int,
    ): List<HistoryArchiveEntry> = delegate.searchHistoryArchive(sessionId, keyword, limit)

    override fun historyArchiveCount(sessionId: String): Int =
        delegate.historyArchiveCount(sessionId)

    override fun clearHistoryArchive(sessionId: String) {
        delegate.clearHistoryArchive(sessionId)
    }

    private fun MemoryDoc.toEntry() = MemoryEntry(
        id = id,
        namespace = namespace,
        text = text,
        createdAt = createdAt,
        title = title,
        group = group,
        tags = tags,
        kind = kind,
        updatedAt = updatedAt,
        key = key,
    )
}
