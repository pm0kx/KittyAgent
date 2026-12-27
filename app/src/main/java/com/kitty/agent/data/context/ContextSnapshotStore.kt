package com.kitty.agent.data.context

import android.content.Context
import com.kitty.agent.agent.util.AgentJson
import kotlinx.serialization.encodeToString
import java.io.File

/**
 * 逐轮上下文快照的持久化存储。
 *
 * 按 sessionId 一个 JSON 文件，落在 app 私有目录 filesDir/context_snapshots/。
 * 进程被系统回收后仍可恢复；不改动 SQLite schema，避免升级迁移风险。
 * 轮次快照有上限（[MAX_SNAPSHOTS]），防止单会话无限增长。
 */
class ContextSnapshotStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "context_snapshots")
    private val lock = Any()

    init {
        if (!dir.exists()) dir.mkdirs()
    }

    private fun fileOf(sessionId: String): File {
        val safe = sessionId.replace(Regex("[^A-Za-z0-9_.-]"), "_")
        return File(dir, "$safe.json")
    }

    fun load(sessionId: String): List<ContextSnapshot> = synchronized(lock) {
        val file = fileOf(sessionId)
        if (!file.exists()) return@synchronized emptyList()
        runCatching {
            AgentJson.json.decodeFromString<List<ContextSnapshot>>(file.readText())
        }.getOrDefault(emptyList())
    }

    /**
     * 用同一轮号的快照覆盖（round 相同视为同一轮，重复事件不堆叠），再按 round 排序、截断。
     */
    fun upsert(sessionId: String, snapshot: ContextSnapshot): List<ContextSnapshot> = synchronized(lock) {
        val current = load(sessionId).toMutableList()
        val idx = current.indexOfFirst { it.round == snapshot.round }
        if (idx >= 0) current[idx] = snapshot else current.add(snapshot)
        val result = current.sortedBy { it.round }.takeLast(MAX_SNAPSHOTS)
        runCatching {
            fileOf(sessionId).writeText(AgentJson.json.encodeToString(result))
        }
        result
    }

    fun clear(sessionId: String) = synchronized(lock) {
        runCatching { fileOf(sessionId).delete() }
    }

    companion object {
        private const val MAX_SNAPSHOTS = 120
    }
}
