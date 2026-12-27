package com.kitty.agent.data.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WorkspaceScopeMigratorTest {
    private fun freshRoot(): File = File(System.getProperty("java.io.tmpdir"), "migrate_${System.nanoTime()}").apply {
        mkdirs()
    }

    @Test
    fun extractSessionIdFromTraceJson() {
        assertEquals("ses_abc123", WorkspaceScopeMigrator.extractSessionId("{\"sessionId\":\"ses_abc123\",\"events\":[]}"))
        assertNull(WorkspaceScopeMigrator.extractSessionId("{\"events\":[]}"))
        assertNull(WorkspaceScopeMigrator.extractSessionId("not json"))
    }

    @Test
    fun migratesTracesBySessionAndRestToLegacy() {
        val root = freshRoot()
        File(root, "trace_100_sesA.json").writeText("{\"sessionId\":\"ses_aaa\",\"events\":[]}")
        File(root, "trace_200_sesB.json").writeText("{\"sessionId\":\"ses_bbb\",\"events\":[]}")
        File(root, "trace_broken.json").writeText("{corrupted")
        File(root, "report.md").writeText("hello")
        File(root, "old_dir").mkdirs()
        File(root, "old_dir/data.txt").writeText("data")

        val stats = WorkspaceScopeMigrator.migrateLocalRoot(root)

        assertEquals(2, stats.traces)
        assertEquals(3, stats.legacy)
        assertEquals(0, stats.failed)
        assertTrue(File(root, "ses_aaa/trace/trace_100_sesA.json").isFile)
        assertTrue(File(root, "ses_bbb/trace/trace_200_sesB.json").isFile)
        assertTrue(File(root, "_legacy/trace_broken.json").isFile)
        assertTrue(File(root, "_legacy/report.md").isFile)
        assertTrue(File(root, "_legacy/old_dir/data.txt").isFile)
        assertFalse(File(root, "report.md").exists())
        assertFalse(File(root, "trace_100_sesA.json").exists())
    }

    @Test
    fun migrationIsIdempotent() {
        val root = freshRoot()
        File(root, "trace_100.json").writeText("{\"sessionId\":\"ses_aaa\"}")
        File(root, "report.md").writeText("hello")
        WorkspaceScopeMigrator.migrateLocalRoot(root)

        val second = WorkspaceScopeMigrator.migrateLocalRoot(root)
        assertEquals(0, second.traces)
        assertEquals(0, second.legacy)
        assertEquals(2, second.skipped) // ses_aaa + _legacy
        assertTrue(File(root, "ses_aaa/trace/trace_100.json").isFile)
        assertTrue(File(root, "_legacy/report.md").isFile)
    }
}
