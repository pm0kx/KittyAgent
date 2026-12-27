package com.kitty.agent.agent

/**
 * 持久化记忆与检查点契约（依赖倒置，位于纯 JVM 的 agent 层）。
 *
 * Android 侧由 `AgentMemoryStore`（SQLiteOpenHelper）实现；测试与纯 JVM 运行可使用内存实现。
 * 由 Koog 唯一编排内核下的能力层与上层"自进化"任务共用同一份记忆数据。
 */
interface MemoryStore {
    fun saveCheckpoint(sessionId: String, checkpointId: String, nodePath: String, dataJson: String)
    fun latestCheckpoint(sessionId: String): MemoryCheckpoint?
    fun clearCheckpoints(sessionId: String)

    fun listMemory(namespace: String): List<MemoryEntry>
    fun searchMemory(namespace: String, keyword: String, limit: Int = 8): List<MemoryEntry>
    fun addMemory(namespace: String, text: String): String

    /** 结构化写入：默认回退到 [addMemory]，由 SQLite 实现覆盖。 */
    fun addMemoryStructured(
        namespace: String,
        text: String,
        title: String = "",
        group: String = "",
        tags: List<String> = emptyList(),
        kind: String = "",
        key: String = "",
    ): String = addMemory(namespace, text)

    /**
     * 统一写入口（带冲突消解结果）：所有写入路径（工具 / 轮末沉淀 / 设置页）共用。
     * 默认回退到 [addMemoryStructured]，由 SQLite 实现覆盖并返回真实 [MemoryWriteOutcome]。
     */
    fun writeMemory(
        namespace: String,
        text: String,
        title: String = "",
        group: String = "",
        tags: List<String> = emptyList(),
        kind: String = "",
        key: String = "",
        source: com.kitty.agent.agent.memory.MemorySource = com.kitty.agent.agent.memory.MemorySource.UNKNOWN,
        /** 已通过审批或无需审批时置 true，允许仲裁冲突按覆盖执行；否则命中仲裁时挂起待裁决。 */
        arbitrationApproved: Boolean = false,
    ): MemoryWriteOutcome = MemoryWriteOutcome(
        id = addMemoryStructured(namespace, text, title, group, tags, kind, key),
    )

    /** 按 id 更新记忆；只读实现默认返回 false。 */
    fun updateMemory(id: String, text: String): Boolean = false

    /** 按 id 删除记忆；只读实现默认返回 false。 */
    fun deleteMemory(id: String): Boolean = false

    /** 按 id 读取单条记忆；默认从 [listMemory] 查找。 */
    fun getMemory(id: String): MemoryEntry? =
        listMemory(ALL_NAMESPACES).firstOrNull { it.id == id }

    // ---- P1：L3/L4 淘汰消息归档（与长期记忆隔离，按 sessionId 分区，供 history_recall 召回） ----

    /** 批量归档被压缩/裁剪淘汰的对话消息；默认 no-op，由 SQLite 实现覆盖。 */
    fun archiveHistory(sessionId: String, entries: List<HistoryArchiveEntry>) = Unit

    /** 按关键词检索本会话的历史归档（BM25 + 子串兜底）；默认返回空。 */
    fun searchHistoryArchive(
        sessionId: String,
        keyword: String,
        limit: Int = 8,
    ): List<HistoryArchiveEntry> = emptyList()

    /** 本会话归档条数；默认 0。 */
    fun historyArchiveCount(sessionId: String): Int = 0

    /** 清空本会话归档；默认 no-op。 */
    fun clearHistoryArchive(sessionId: String) = Unit

    companion object {
        const val ALL_NAMESPACES = "__all__"
        const val DEFAULT_NAMESPACE = "default"
    }
}

data class MemoryCheckpoint(
    val checkpointId: String,
    val nodePath: String,
    val dataJson: String,
    val createdAt: Long = 0L,
)

/** 统一写入结果：区分「新增」「覆盖」「待仲裁」，便于向模型、审批与用户反馈。 */
data class MemoryWriteOutcome(
    val id: String,
    val overwritten: Boolean = false,
    val reason: String = "",
    /** 行动规则冲突且未获裁决，本次未落库，等待审批并列展示后由用户裁决。 */
    val pendingArbitration: Boolean = false,
)

/**
 * 长期记忆条目。结构化字段沿用认知分型模型（title/group/tags/kind/updatedAt），
 * 并支持可选 [key]（画像键值化：同 namespace + 同 key 确定性覆盖）。
 * 全部带默认值，历史四参构造与既有测试完全兼容。
 */
data class MemoryEntry(
    val id: String,
    val namespace: String,
    val text: String,
    val createdAt: Long = 0L,
    val title: String = "",
    val group: String = "",
    val tags: List<String> = emptyList(),
    val kind: String = "",
    val updatedAt: Long = createdAt,
    val key: String = "",
)

/**
 * P1：被 L3 摘要压缩或 L4 硬预算裁剪淘汰的对话消息原文。
 * 与 [MemoryEntry] 长期记忆严格隔离：不参与冲突消解、不进入记忆表，
 * 仅按 [sessionId] 归属本会话，供 `history_recall` 工具按需召回。
 */
data class HistoryArchiveEntry(
    val id: String = "",
    val sessionId: String = "",
    val role: String = "",
    val text: String,
    val createdAt: Long = 0L,
)
