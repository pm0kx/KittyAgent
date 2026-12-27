package com.kitty.agent.agent.context

import com.kitty.agent.agent.workspace.VirtualFileSystem
import java.security.MessageDigest

/**
 * 工作区可逆缓存：把归约前的工具输出原文按 SHA-256 内容哈希落盘到 `.kitty-context/`，
 * 供模型通过 read_file 按需取回全文。内容寻址天然去重，重复输出不重复占空间。
 */
class ReversibleContextCache(
    private val vfs: VirtualFileSystem,
    private val dir: String = ContentAwareReducer.CACHE_DIR,
) : ContentAwareReducer.ReversibleSink {

    override suspend fun save(raw: String): String? = runCatching {
        val rel = pathFor(raw, dir)
        if (!vfs.exists(rel)) vfs.writeText(rel, raw)
        rel
    }.getOrNull()

    companion object {
        /** 内容寻址路径（SHA-256 前 20 hex）；dry-run 决策与真实落盘共用同一路径。 */
        fun pathFor(raw: String, dir: String = ContentAwareReducer.CACHE_DIR): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            val name = digest.joinToString("") { "%02x".format(it) }.take(20) + ".txt"
            return "$dir/$name"
        }
    }
}
