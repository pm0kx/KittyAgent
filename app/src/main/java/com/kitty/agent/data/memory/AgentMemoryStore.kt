package com.kitty.agent.data.memory

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.kitty.agent.agent.HistoryArchiveEntry
import com.kitty.agent.agent.MemoryWriteOutcome
import com.kitty.agent.agent.memory.MemoryConflictResolver
import com.kitty.agent.agent.memory.MemoryKindPolicy
import com.kitty.agent.agent.memory.MemorySource
import com.kitty.agent.agent.memory.bm25Search
import org.json.JSONArray

/**
 * L1 · 持久化记忆底座（原生 SQLiteOpenHelper，与 SessionStore 同风格，零新增依赖）。
 *
 * v2：引入 Zorv AI（Apache-2.0）的认知分型模型与 BM25 检索算法，存储仍为 SQLite：
 *   1) checkpoint  —— 工具副作用/中间现场的快照，抗进程被杀后恢复；
 *   2) 长期记忆    —— 结构化记忆片段（title/group/tags/kind），BM25 排序 + 子串兜底 +
 *                     认知分型时效权重（情节过期降权、工作记忆超期出局），完全离线。
 * v4（P1）：追加 history_archive 表，按 session_id 隔离归档被 L3/L4 淘汰的对话原文，
 *          供 history_recall 召回；与 memory_docs 长期记忆严格分离，不参与冲突消解。
 *
 * 迁移策略：v1→v2 / v2→v3 仅 ALTER TABLE 追加列（带默认值），v3→v4 仅 CREATE TABLE，
 * 老用户 agent_memory.db 原样保留，零数据丢失。
 */
data class MemoryDoc(
    val id: String,
    val namespace: String,
    val text: String,
    val createdAt: Long,
    val title: String = "",
    val group: String = "",
    val tags: List<String> = emptyList(),
    val kind: String = "",
    val updatedAt: Long = createdAt,
    val key: String = "",
)

class AgentMemoryStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext, DB_NAME, null, DB_VERSION,
) {
    private val lock = Any()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE checkpoints (
                session_id TEXT NOT NULL,
                checkpoint_id TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                node_path TEXT NOT NULL DEFAULT '',
                data_json TEXT NOT NULL,
                PRIMARY KEY (session_id, checkpoint_id)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE memory_docs (
                id TEXT PRIMARY KEY NOT NULL,
                namespace TEXT NOT NULL,
                text TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                title TEXT NOT NULL DEFAULT '',
                group_name TEXT NOT NULL DEFAULT '',
                tags_json TEXT NOT NULL DEFAULT '[]',
                kind TEXT NOT NULL DEFAULT '',
                updated_at INTEGER NOT NULL DEFAULT 0,
                mem_key TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_memory_ns ON memory_docs(namespace)")
        db.execSQL("CREATE INDEX idx_memory_key ON memory_docs(namespace, mem_key)")
        db.execSQL("CREATE INDEX idx_checkpoints_session ON checkpoints(session_id, created_at DESC)")
        createHistoryArchiveTable(db)
    }

    private fun createHistoryArchiveTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS history_archive (
                id TEXT PRIMARY KEY NOT NULL,
                session_id TEXT NOT NULL,
                role TEXT NOT NULL DEFAULT '',
                text TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_history_session ON history_archive(session_id, created_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v1 → v2：追加结构化列，保留既有记忆数据；updated_at 初值回退到 created_at。
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE memory_docs ADD COLUMN title TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE memory_docs ADD COLUMN group_name TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE memory_docs ADD COLUMN tags_json TEXT NOT NULL DEFAULT '[]'")
            db.execSQL("ALTER TABLE memory_docs ADD COLUMN kind TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE memory_docs ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE memory_docs SET updated_at = created_at WHERE updated_at <= 0")
        }
        // v2 → v3：画像键值化，追加可选 mem_key 列与联合索引，旧记忆 key 为空不受影响。
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE memory_docs ADD COLUMN mem_key TEXT NOT NULL DEFAULT ''")
            db.execSQL("CREATE INDEX idx_memory_key ON memory_docs(namespace, mem_key)")
        }
        // v3 → v4：P1 历史归档表，仅新增表与索引，既有记忆/checkpoint 零改动。
        if (oldVersion < 4) createHistoryArchiveTable(db)
    }

    // ---------------- checkpoint ----------------
    fun saveCheckpoint(sessionId: String, checkpointId: String, nodePath: String, dataJson: String) =
        synchronized(lock) {
            writableDatabase.insertWithOnConflict(
                "checkpoints", null,
                ContentValues().apply {
                    put("session_id", sessionId)
                    put("checkpoint_id", checkpointId)
                    put("created_at", System.currentTimeMillis())
                    put("node_path", nodePath)
                    put("data_json", dataJson)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }

    fun latestCheckpoint(sessionId: String): CheckpointRecord? = synchronized(lock) {
        readableDatabase.query(
            "checkpoints", arrayOf("checkpoint_id", "node_path", "data_json", "created_at"),
            "session_id = ?", arrayOf(sessionId), null, null, "created_at DESC", "1",
        ).use { c ->
            if (!c.moveToFirst()) null else CheckpointRecord(
                checkpointId = c.getString(0), nodePath = c.getString(1),
                dataJson = c.getString(2), createdAt = c.getLong(3),
            )
        }
    }

    fun clearCheckpoints(sessionId: String) = synchronized(lock) {
        writableDatabase.delete("checkpoints", "session_id = ?", arrayOf(sessionId))
    }

    // ---------------- 长期记忆 ----------------
    fun addMemory(
        namespace: String,
        text: String,
        id: String = "mem_${System.currentTimeMillis()}_${text.hashCode()}",
        title: String = "",
        group: String = "",
        tags: List<String> = emptyList(),
        kind: String = "",
        key: String = "",
    ): String = writeMemory(namespace, text, id, title, group, tags, kind, key).id

    /**
     * 统一写入入口（全路径冲突消解）：所有写入都经此，先按 [MemoryConflictResolver] 决策。
     *  - semantic：高相似覆盖；episodic：认知纠正（时间+多维置信度）物理覆盖；
     *  - procedural：仲裁，优先级自动裁决或挂起待审批；显式 key 对任意 kind 确定性覆盖；
     *  - working：直接新增。
     */
    fun writeMemory(
        namespace: String,
        text: String,
        id: String = "mem_${System.currentTimeMillis()}_${text.hashCode()}",
        title: String = "",
        group: String = "",
        tags: List<String> = emptyList(),
        kind: String = "",
        key: String = "",
        source: MemorySource = MemorySource.UNKNOWN,
        arbitrationApproved: Boolean = false,
    ): MemoryWriteOutcome = synchronized(lock) {
        val now = System.currentTimeMillis()
        val resolvedKind = MemoryKindPolicy.resolve(kind, title, text, tags)
        val existing = load(namespace, Int.MAX_VALUE)
        val incoming = MemoryConflictResolver.Item(
            namespace = namespace, text = text, title = title, group = group,
            tags = tags, kind = resolvedKind, key = key,
            createdAt = now, source = source,
        )
        val existingItems = existing.map { doc ->
            MemoryConflictResolver.Item(
                id = doc.id, namespace = doc.namespace, text = doc.text,
                title = doc.title, group = doc.group, tags = doc.tags,
                kind = MemoryKindPolicy.resolve(doc.kind, doc.title, doc.text, doc.tags),
                key = doc.key, createdAt = doc.createdAt, source = MemorySource.UNKNOWN,
            )
        }

        fun applyOverwrite(targetId: String, reason: String): MemoryWriteOutcome {
            writableDatabase.update(
                "memory_docs",
                ContentValues().apply {
                    put("text", text)
                    put("title", title)
                    put("group_name", group)
                    put("tags_json", encodeTags(tags))
                    put("kind", resolvedKind.key)
                    // 带 key 覆盖时更新 key；无 key 的高相似/认知纠正覆盖保留旧 key，避免画像键丢失
                    if (key.isNotBlank()) put("mem_key", key.trim())
                    put("updated_at", now)
                },
                "id = ?", arrayOf(targetId),
            )
            return MemoryWriteOutcome(targetId, overwritten = true, reason = reason)
        }

        when (val decision = MemoryConflictResolver.decide(incoming, existingItems, now)) {
            is MemoryConflictResolver.Decision.Overwrite ->
                applyOverwrite(decision.targetId, decision.reason)
            is MemoryConflictResolver.Decision.Arbitrate -> {
                if (!arbitrationApproved) {
                    return@synchronized MemoryWriteOutcome(
                        id = "", overwritten = false,
                        reason = decision.reason, pendingArbitration = true,
                    )
                }
                applyOverwrite(decision.targetId, "${decision.reason},approved")
            }
            MemoryConflictResolver.Decision.Insert -> {
                writableDatabase.insertWithOnConflict(
                    "memory_docs", null,
                    ContentValues().apply {
                        put("id", id)
                        put("namespace", namespace)
                        put("text", text)
                        put("created_at", now)
                        put("title", title)
                        put("group_name", group)
                        put("tags_json", encodeTags(tags))
                        put("kind", resolvedKind.key)
                        put("updated_at", now)
                        put("mem_key", key.trim())
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
                MemoryWriteOutcome(id, overwritten = false)
            }
        }
    }

    fun updateMemory(id: String, text: String) = synchronized(lock) {
        writableDatabase.update(
            "memory_docs", ContentValues().apply {
                put("text", text)
                put("updated_at", System.currentTimeMillis())
            },
            "id = ?", arrayOf(id),
        )
    }

    fun getMemory(id: String): MemoryDoc? = synchronized(lock) {
        readableDatabase.query(
            "memory_docs", COLUMNS, "id = ?", arrayOf(id), null, null, null, "1",
        ).use { c -> if (c.moveToFirst()) readDoc(c) else null }
    }

    /**
     * 检索（Zorv AI BM25 策略 + 认知分型时效权重）：
     *  1) BM25 排序：索引文本 = title + text + tags + group，中文 CJK bigram+单字免词典；
     *  2) 子串包含兜底：BM25 零命中但子串包含的条目追加在后，召回只增不减；
     *  3) 认知分型权重：情节过期降权、工作记忆超期出局，抑制上下文单调膨胀。
     */
    fun searchMemory(namespace: String, keyword: String, limit: Int = 8): List<MemoryDoc> = synchronized(lock) {
        val all = load(namespace, limit = Int.MAX_VALUE)
        val q = keyword.trim().lowercase()
        val candidates = if (q.isEmpty()) all else {
            val docs = all.map { it.id to indexTextOf(it) }
            val hits = bm25Search(documents = docs, query = keyword, topK = all.size)
            val hitIds = hits.mapTo(HashSet()) { it.id }
            val byId = all.associateBy { it.id }
            val ranked = hits.mapNotNull { byId[it.id] }
            if (ranked.size == all.size) ranked else {
                val fallback = all.filter { doc ->
                    doc.id !in hitIds && (
                        doc.text.lowercase().contains(q) ||
                            doc.title.lowercase().contains(q) ||
                            doc.group.lowercase().contains(q) ||
                            doc.tags.any { it.lowercase().contains(q) }
                        )
                }
                ranked + fallback
            }
        }
        val now = System.currentTimeMillis()
        candidates.mapIndexed { idx, doc ->
            val kind = MemoryKindPolicy.resolve(doc.kind, doc.title, doc.text, doc.tags)
            val weight = MemoryKindPolicy.weightOf(kind, (now - doc.updatedAt).coerceAtLeast(0L))
            Triple(doc, weight, idx)
        }.filter { it.second > 0.0 }
            .sortedWith(compareByDescending<Triple<MemoryDoc, Double, Int>> { it.second }
                .thenBy { it.third })
            .take(limit)
            .map { it.first }
    }

    fun listMemory(namespace: String): List<MemoryDoc> = synchronized(lock) {
        load(namespace, limit = Int.MAX_VALUE)
    }

    /** 返回所有已使用的命名空间，供 UI 生成筛选标签。 */
    fun listNamespaces(): List<String> = synchronized(lock) {
        readableDatabase.rawQuery(
            "SELECT DISTINCT namespace FROM memory_docs ORDER BY namespace", null,
        ).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
    }

    fun memoryCount(): Int = synchronized(lock) {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM memory_docs", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun deleteMemory(id: String) = synchronized(lock) {
        writableDatabase.delete("memory_docs", "id = ?", arrayOf(id))
    }

    // ---------------- P1：对话历史归档（L3/L4 淘汰消息） ----------------

    /** 按 session_id 批量落盘被淘汰的对话消息；单会话保留最近 [MAX_ARCHIVE_PER_SESSION] 条防膨胀。 */
    fun archiveHistory(sessionId: String, entries: List<HistoryArchiveEntry>) = synchronized(lock) {
        if (sessionId.isBlank() || entries.isEmpty()) return@synchronized
        val now = System.currentTimeMillis()
        val db = writableDatabase
        db.beginTransaction()
        try {
            entries.forEachIndexed { idx, entry ->
                if (entry.text.isBlank()) return@forEachIndexed
                db.insertWithOnConflict(
                    "history_archive", null,
                    ContentValues().apply {
                        put("id", "ha_${now}_${idx}_${entry.text.hashCode()}")
                        put("session_id", sessionId)
                        put("role", entry.role)
                        put("text", entry.text)
                        // 用 now+idx 保证同批次按原顺序排列
                        put("created_at", now + idx)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            db.execSQL(
                "DELETE FROM history_archive WHERE session_id = ? AND id NOT IN (" +
                    "SELECT id FROM history_archive WHERE session_id = ? " +
                    "ORDER BY created_at DESC LIMIT ?)",
                arrayOf(sessionId, sessionId, MAX_ARCHIVE_PER_SESSION.toString()),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** 复用 BM25 + 子串兜底检索本会话历史归档；关键词为空时返回最近 [limit] 条。 */
    fun searchHistoryArchive(sessionId: String, keyword: String, limit: Int = 8): List<HistoryArchiveEntry> =
        synchronized(lock) {
            val all = readableDatabase.query(
                "history_archive", ARCHIVE_COLUMNS, "session_id = ?", arrayOf(sessionId),
                null, null, "created_at DESC", null,
            ).use { c -> buildList { while (c.moveToNext()) add(readArchive(c)) } }
            if (all.isEmpty()) return@synchronized emptyList()
            val q = keyword.trim().lowercase()
            if (q.isEmpty()) return@synchronized all.take(limit)
            val docs = all.map { it.id to it.text }
            val hits = bm25Search(documents = docs, query = keyword, topK = all.size)
            val hitIds = hits.mapTo(HashSet()) { it.id }
            val byId = all.associateBy { it.id }
            val ranked = hits.mapNotNull { byId[it.id] }
            val fallback = all.filter { it.id !in hitIds && it.text.lowercase().contains(q) }
            (ranked + fallback).take(limit)
        }

    fun historyArchiveCount(sessionId: String): Int = synchronized(lock) {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM history_archive WHERE session_id = ?", arrayOf(sessionId),
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    fun clearHistoryArchive(sessionId: String) = synchronized(lock) {
        writableDatabase.delete("history_archive", "session_id = ?", arrayOf(sessionId))
    }

    private fun readArchive(c: android.database.Cursor): HistoryArchiveEntry = HistoryArchiveEntry(
        id = c.getString(0),
        sessionId = c.getString(1),
        role = c.getString(2).orEmpty(),
        text = c.getString(3).orEmpty(),
        createdAt = c.getLong(4),
    )

    /** 导出为 {"memories":[...]} 格式（Zorv AI 兼容格式，含结构化字段）。 */
    fun exportJson(): String = synchronized(lock) {
        val arr = JSONArray()
        load(ALL_NAMESPACES, Int.MAX_VALUE).forEach { doc ->
            arr.put(
                org.json.JSONObject().apply {
                    put("id", doc.id)
                    put("namespace", doc.namespace)
                    put("content", doc.text)
                    put("title", doc.title)
                    put("group", doc.group)
                    put("tags", encodeTags(doc.tags))
                    put("kind", doc.kind)
                    put("key", doc.key)
                    put("createdAt", doc.createdAt)
                    put("updatedAt", doc.updatedAt)
                },
            )
        }
        org.json.JSONObject().put("memories", arr).toString(2)
    }

    private fun load(namespace: String, limit: Int): List<MemoryDoc> {
        val all = namespace == ALL_NAMESPACES
        return readableDatabase.query(
            "memory_docs", COLUMNS,
            if (all) null else "namespace = ?",
            if (all) null else arrayOf(namespace),
            null, null, "created_at DESC", limit.toString(),
        ).use { c ->
            buildList { while (c.moveToNext()) add(readDoc(c)) }
        }
    }

    private fun readDoc(c: android.database.Cursor): MemoryDoc = MemoryDoc(
        id = c.getString(0),
        namespace = c.getString(1),
        text = c.getString(2),
        createdAt = c.getLong(3),
        title = c.getString(4).orEmpty(),
        group = c.getString(5).orEmpty(),
        tags = decodeTags(c.getString(6).orEmpty()),
        kind = c.getString(7).orEmpty(),
        updatedAt = c.getLong(8).takeIf { it > 0 } ?: c.getLong(3),
        key = c.getString(9).orEmpty(),
    )

    private fun indexTextOf(doc: MemoryDoc): String = buildString {
        if (doc.title.isNotBlank()) append(doc.title).append(' ')
        append(doc.text).append(' ')
        if (doc.tags.isNotEmpty()) append(doc.tags.joinToString(" ")).append(' ')
        if (doc.group.isNotBlank()) append(doc.group)
    }

    private fun encodeTags(tags: List<String>): String {
        val arr = JSONArray()
        tags.filter { it.isNotBlank() }.forEach { arr.put(it) }
        return arr.toString()
    }

    private fun decodeTags(json: String): List<String> = runCatching {
        val arr = JSONArray(json)
        buildList { for (i in 0 until arr.length()) add(arr.optString(i)) }.filter { it.isNotBlank() }
    }.getOrDefault(emptyList())

    companion object {
        private const val DB_NAME = "agent_memory.db"
        private const val DB_VERSION = 4
        /** P1：单会话历史归档上限，防止长会话无限膨胀。 */
        private const val MAX_ARCHIVE_PER_SESSION = 400
        const val ALL_NAMESPACES = "__all__"
        const val DEFAULT_NAMESPACE = "default"
        private val COLUMNS = arrayOf(
            "id", "namespace", "text", "created_at", "title", "group_name", "tags_json", "kind", "updated_at", "mem_key",
        )
        private val ARCHIVE_COLUMNS = arrayOf("id", "session_id", "role", "text", "created_at")
    }
}

data class CheckpointRecord(
    val checkpointId: String,
    val nodePath: String,
    val dataJson: String,
    val createdAt: Long,
)
