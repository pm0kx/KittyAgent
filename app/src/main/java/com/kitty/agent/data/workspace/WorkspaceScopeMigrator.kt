package com.kitty.agent.data.workspace

import android.content.Context
import com.kitty.agent.agent.workspace.SessionWorkspace
import com.kitty.agent.agent.workspace.VirtualFileSystem
import com.kitty.agent.agent.workspace.Workspace
import com.kitty.agent.agent.workspace.WorkspaceKind
import com.kitty.agent.data.log.AppLogger
import java.io.File

/**
 * 会话作用域目录一次性迁移（不做旧路径兼容）。
 *
 * 旧版本把 trace_*.json 与工具产出直接散落在工作区根，所有会话混在一起。
 * 新版本统一为 `<workspace>/<sessionId>/trace/` 与 `<workspace>/<sessionId>/...`：
 *  - `trace_*.json`：解析 JSON 内 `sessionId` 字段，精确归位到 `<sessionDir>/trace/<name>`；
 *    解析失败则落入 `_legacy/`。
 *  - 其余无会话标识的旧文件/目录：整体落入 `_legacy/`，保留不丢失。
 *
 * 幂等：已存在的会话目录（含 trace 子目录）与 `_legacy` 跳过，重复执行不产生嵌套。
 */
object WorkspaceScopeMigrator {
    data class Stats(
        var traces: Int = 0,
        var legacy: Int = 0,
        var skipped: Int = 0,
        var failed: Int = 0,
    )

    /** 从 trace JSON 中提取 sessionId（不依赖 kotlinx.serialization，纯文本正则）。 */
    fun extractSessionId(json: String): String? {
        val match = Regex("\"sessionId\"\\s*:\\s*\"([^\"]+)\"").find(json) ?: return null
        val raw = match.groupValues[1].trim()
        return raw.ifEmpty { null }
    }

    /** 迁移本地/外部工作区根目录（纯 JVM，可单测）。 */
    fun migrateLocalRoot(root: File): Stats {
        val stats = Stats()
        if (!root.isDirectory) return stats
        val children = root.listFiles() ?: return stats
        for (child in children) {
            when {
                child.name == SessionWorkspace.LEGACY_DIR -> stats.skipped++
                isSessionDir(child) -> stats.skipped++
                isTraceFile(child.name) -> {
                    val sid = child.takeIf { it.isFile }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }
                        ?.let { extractSessionId(it) }
                    val target = if (sid != null) {
                        File(File(root, SessionWorkspace.dirName(sid)), "${SessionWorkspace.TRACE_DIR}/${child.name}")
                    } else {
                        File(File(root, SessionWorkspace.LEGACY_DIR), child.name)
                    }
                    if (move(child, target)) {
                        if (sid != null) stats.traces++ else stats.legacy++
                    } else stats.failed++
                }
                else -> {
                    val target = File(File(root, SessionWorkspace.LEGACY_DIR), child.name)
                    if (move(child, target)) stats.legacy++ else stats.failed++
                }
            }
        }
        return stats
    }

    private fun isTraceFile(name: String): Boolean =
        name.startsWith("trace_") && name.endsWith(".json")

    /** 识别已迁移的会话目录：目录名来自会话 id 模式，或内含 trace 子目录。 */
    private fun isSessionDir(file: File): Boolean {
        if (!file.isDirectory) return false
        val name = file.name
        val looksLikeSession = name.startsWith("ses_") || name.startsWith("sub_") ||
            name == "unknown_session"
        return looksLikeSession || File(file, SessionWorkspace.TRACE_DIR).isDirectory
    }

    /** 目录内移动，优先 renameTo，跨挂载点时回退为复制+删除。 */
    private fun move(src: File, dst: File): Boolean {
        if (src.absolutePath == dst.absolutePath) return true
        dst.parentFile?.mkdirs()
        if (src.renameTo(dst)) return true
        return runCatching {
            if (src.isDirectory) {
                dst.mkdirs()
                src.listFiles()?.forEach { child ->
                    if (!move(child, File(dst, child.name))) throw IllegalStateException("copy failed: ${child.name}")
                }
                src.delete()
            } else {
                src.copyTo(dst, overwrite = true)
                src.delete()
            }
            true
        }.getOrDefault(false)
    }

    /** 迁移全部工作区 + trace 回退目录；入口由 AppContainer 在后台一次性调用。 */
    suspend fun migrateAll(context: Context, workspaces: List<Workspace>, fallbackTracesDir: File) {
        val appContext = context.applicationContext
        val all = buildList {
            addAll(workspaces)
            if (none { it.id == "default" }) add(WorkspaceFactory.defaultWorkspace(appContext))
        }
        for (ws in all) {
            runCatching {
                when (ws.kind) {
                    WorkspaceKind.LOCAL, WorkspaceKind.EXTERNAL -> {
                        val root = ws.path?.let(::File)
                        if (root?.isDirectory == true) {
                            val s = migrateLocalRoot(root)
                            AppLogger.i(
                                "WorkspaceMigrator",
                                "工作区[${ws.name}]迁移完成: trace=${s.traces} legacy=${s.legacy} skip=${s.skipped} fail=${s.failed}",
                            )
                        }
                    }
                    WorkspaceKind.SAF -> migrateSafRoot(appContext, ws)
                }
            }.onFailure { e ->
                AppLogger.w("WorkspaceMigrator", "工作区[${ws.name}]迁移失败: ${e.message}", e)
            }
        }
        if (fallbackTracesDir.isDirectory) {
            runCatching {
                val s = migrateLocalRoot(fallbackTracesDir)
                AppLogger.i(
                    "WorkspaceMigrator",
                    "回退 traces 目录迁移完成: trace=${s.traces} legacy=${s.legacy} skip=${s.skipped} fail=${s.failed}",
                )
            }.onFailure { e ->
                AppLogger.w("WorkspaceMigrator", "回退 traces 目录迁移失败: ${e.message}", e)
            }
        }
    }

    /** SAF 工作区迁移：基于 VFS 逐文件复制到会话作用域路径，再删除旧条目。 */
    private suspend fun migrateSafRoot(context: Context, ws: Workspace) {
        val uri = ws.uri ?: return
        val base = runCatching { WorkspaceFactory.create(context, ws) }.getOrNull() ?: return
        val top = runCatching { base.list(".") }.getOrDefault(emptyList())
        var traces = 0
        var legacy = 0
        for (entry in top) {
            if (entry.name == SessionWorkspace.LEGACY_DIR || isSafSessionDir(base, entry.name)) continue
            runCatching {
                if (entry.isDirectory) {
                    copyTree(base, entry.relPath, "${SessionWorkspace.LEGACY_DIR}/${entry.name}")
                    base.delete(entry.relPath, recursive = true)
                    legacy++
                } else {
                    val sid = if (isTraceFile(entry.name)) {
                        runCatching { base.readText(entry.relPath, 4 * 1024 * 1024) }.getOrNull()
                            ?.let { extractSessionId(it) }
                    } else null
                    val targetRel = if (sid != null) {
                        "${SessionWorkspace.dirName(sid)}/${SessionWorkspace.TRACE_DIR}/${entry.name}"
                    } else {
                        "${SessionWorkspace.LEGACY_DIR}/${entry.name}"
                    }
                    val bytes = base.readBytes(entry.relPath, 64 * 1024 * 1024)
                    // 通过 base 直接写目标路径（含会话前缀），避免再套一层 SessionScopedFileSystem。
                    base.writeBytes(targetRel, bytes)
                    base.delete(entry.relPath, recursive = false)
                    if (sid != null) traces++ else legacy++
                }
            }.onFailure { e ->
                AppLogger.w("WorkspaceMigrator", "SAF 迁移条目失败[${entry.name}]: ${e.message}")
            }
        }
        AppLogger.i("WorkspaceMigrator", "SAF 工作区[${ws.name}]迁移完成: trace=$traces legacy=$legacy")
    }

    private suspend fun isSafSessionDir(base: VirtualFileSystem, name: String): Boolean {
        if (name.startsWith("ses_") || name.startsWith("sub_") || name == "unknown_session") return true
        return runCatching { base.isDirectory("$name/${SessionWorkspace.TRACE_DIR}") }.getOrDefault(false)
    }

    private suspend fun copyTree(base: VirtualFileSystem, fromRel: String, toRel: String) {
        val entries = base.walk(fromRel, maxDepth = 16, maxEntries = 8000)
        for (entry in entries) {
            if (!entry.isDirectory) {
                val suffix = entry.relPath.removePrefix(fromRel).trimStart('/')
                val target = if (suffix.isEmpty()) toRel else "$toRel/$suffix"
                val bytes = base.readBytes(entry.relPath, 64 * 1024 * 1024)
                base.writeBytes(target, bytes)
            }
        }
    }
}
