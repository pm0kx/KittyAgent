package com.kitty.agent.agent.workspace

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SessionScopedFileSystemTest {
    private fun freshRoot(): File = File(System.getProperty("java.io.tmpdir"), "scoped_vfs_${System.nanoTime()}").apply {
        mkdirs()
    }

    @Test
    fun isolatesSessionsAndStripsPrefix() = runBlocking {
        val root = freshRoot()
        val base = LocalFileSystem(root)
        val a = SessionScopedFileSystem(base, "ses_aaa")
        val b = SessionScopedFileSystem(base, "ses_bbb")

        a.writeText("note.txt", "A")
        b.writeText("note.txt", "B")
        a.writeText(SessionWorkspace.traceRel("trace_1.json"), "{\"sessionId\":\"ses_aaa\"}")

        assertEquals("A", a.readText("note.txt"))
        assertEquals("B", b.readText("note.txt"))
        assertEquals(listOf("note.txt", "trace"), a.list(".").map { it.name }.sorted())
        assertEquals("trace/trace_1.json", a.list("trace").single().relPath)
        assertEquals("{\"sessionId\":\"ses_aaa\"}", a.readText("trace/trace_1.json"))
        assertFalse(b.exists("trace/trace_1.json"))
        // 物理上确实分散在两个会话目录下
        assertTrue(File(root, "ses_aaa/note.txt").isFile)
        assertTrue(File(root, "ses_bbb/note.txt").isFile)
    }

    @Test
    fun freshSessionListsEmptyWithoutError() = runBlocking {
        val root = freshRoot()
        val scoped = SessionScopedFileSystem(LocalFileSystem(root), "ses_new")
        assertTrue(scoped.list(".").isEmpty())
        assertTrue(scoped.walk(".").isEmpty())
        assertFalse(scoped.exists("anything.txt"))
    }

    @Test
    fun sanitizesSessionDirName() {
        assertEquals("ses_123abc", SessionWorkspace.dirName("ses_123abc"))
        assertEquals("etc", SessionWorkspace.dirName("../../etc")) // 仅保留白名单字符，路径分隔符被剔除
        assertEquals("abcd", SessionWorkspace.dirName("a/b\\c:d"))
        assertEquals("unknown_session", SessionWorkspace.dirName("///"))
        assertEquals("A_1-b", SessionWorkspace.dirName("A_1-b"))
    }

    @Test
    fun deleteScopedEntryDoesNotAffectOtherSession() = runBlocking {
        val root = freshRoot()
        val base = LocalFileSystem(root)
        val a = SessionScopedFileSystem(base, "ses_a")
        val b = SessionScopedFileSystem(base, "ses_b")
        a.writeText("file.txt", "A")
        b.writeText("file.txt", "B")
        assertTrue(a.delete("file.txt"))
        assertFalse(a.exists("file.txt"))
        assertEquals("B", b.readText("file.txt"))
    }
}
