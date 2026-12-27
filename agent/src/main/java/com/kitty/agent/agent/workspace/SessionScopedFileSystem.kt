package com.kitty.agent.agent.workspace

/**
 * 会话级文件隔离约定（纯 JVM，零 Android 依赖，可单测）。
 *
 * 统一目录结构：
 * ```
 * <workspace>/
 *   <sessionId>/            # 每个会话独占的文件根
 *     trace/                # 该会话的结构化 trace 与审计包
 *       trace_*.json
 *   _legacy/                # 旧版本散落文件的迁移落点（无会话标识）
 * ```
 *
 * 在会话作用域内，工具与 UI 看到的相对路径仍以会话根为 "."，例如 `foo.txt`、`trace/trace_x.json`；
 * 由 [SessionScopedFileSystem] 负责映射到物理 `<sessionId>/...` 并剥离返回路径前缀。
 */
object SessionWorkspace {
    /** 会话目录名（trace 落点与之配套）。 */
    const val TRACE_DIR = "trace"

    /** 旧版本无会话标识文件的迁移目录。 */
    const val LEGACY_DIR = "_legacy"

    /** 会话目录名白名单清洗，防止 sessionId 含路径分隔符造成越界。 */
    fun dirName(sessionId: String): String {
        val safe = sessionId.trim().filter { it.isLetterOrDigit() || it == '_' || it == '-' }
        return safe.ifEmpty { "unknown_session" }
    }

    /** trace 文件相对会话根的路径（含 trace/ 前缀）。 */
    fun traceRel(name: String): String = "$TRACE_DIR/$name"
}

/**
 * 将会话作用域叠加到任意 [VirtualFileSystem] 之上：所有相对路径前缀为 `<sessionDir>/`，
 * 返回的 [FsEntry.relPath] 剥掉该前缀，从而对上层（工具、文件页、编辑器、trace 页）完全透明。
 *
 * 兼容 LOCAL / EXTERNAL / SAF 三种工作区，因为它们都实现 [VirtualFileSystem]。
 */
class SessionScopedFileSystem(
    private val base: VirtualFileSystem,
    private val sessionDir: String,
) : VirtualFileSystem {
    private val dir = SessionWorkspace.dirName(sessionDir)
    private val prefix = "$dir/"

    override val displayRoot: String = "${base.displayRoot}/$dir"
    override val writable: Boolean = base.writable

    private fun full(rel: String): String {
        val n = normalizeRelative(rel)
        return if (n == ".") dir else "$dir/$n"
    }

    private fun strip(relPath: String): String = when {
        relPath == dir -> "."
        relPath.startsWith(prefix) -> relPath.removePrefix(prefix)
        else -> relPath
    }

    override suspend fun list(rel: String): List<FsEntry> {
        // 首次进入会话时目录尚不存在，视为空目录而非报错。
        if (!base.exists(dir)) return emptyList()
        return base.list(full(rel)).map { it.copy(relPath = strip(it.relPath)) }
    }

    override suspend fun readText(rel: String, maxBytes: Int): String =
        base.readText(full(rel), maxBytes)

    override suspend fun readBytes(rel: String, maxBytes: Int): ByteArray =
        base.readBytes(full(rel), maxBytes)

    override suspend fun writeText(rel: String, content: String) =
        base.writeText(full(rel), content)

    override suspend fun writeBytes(rel: String, bytes: ByteArray) =
        base.writeBytes(full(rel), bytes)

    override suspend fun exists(rel: String): Boolean = base.exists(full(rel))

    override suspend fun isDirectory(rel: String): Boolean = base.isDirectory(full(rel))

    override suspend fun delete(rel: String, recursive: Boolean): Boolean =
        base.delete(full(rel), recursive)

    override suspend fun walk(rel: String, maxDepth: Int, maxEntries: Int): List<FsEntry> {
        if (!base.exists(dir)) return emptyList()
        return base.walk(full(rel), maxDepth, maxEntries).map { it.copy(relPath = strip(it.relPath)) }
    }
}
