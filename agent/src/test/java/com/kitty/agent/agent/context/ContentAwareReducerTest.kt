package com.kitty.agent.agent.context

import kotlinx.coroutines.runBlocking
import ai.koog.prompt.message.Message
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.message.RequestMetaInfo
import ai.koog.prompt.message.ResponseMetaInfo
import kotlin.time.toKotlinInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentAwareReducerTest {

    @Test
    fun routesJsonCodeLogAndPlain() {
        val json = """{"items":[{"id":1,"name":"${"a".repeat(60)}"},{"id":2,"name":"b"}]}"""
        assertEquals(ContentAwareReducer.Kind.JSON, ContentAwareReducer.detect(json))

        val code = """
            package com.example
            import kotlin.collections.*
            class Foo {
                fun bar(x: Int): String {
                    return "value = " + x
                }
            }
        """.trimIndent()
        assertEquals(ContentAwareReducer.Kind.CODE, ContentAwareReducer.detect(code))

        val log = listOf(
            "2026-01-01 10:00:00 INFO starting",
            "2026-01-01 10:00:01 WARN slow query",
            "2026-01-01 10:00:02 ERROR failed: java.lang.IllegalStateException",
            "2026-01-01 10:00:03 INFO retrying",
        ).joinToString("\n")
        assertEquals(ContentAwareReducer.Kind.LOG, ContentAwareReducer.detect(log))
        assertEquals(ContentAwareReducer.Kind.PLAIN, ContentAwareReducer.detect("short text"))
    }

    @Test
    fun shortOutputIsNotReduced() {
        runBlocking {    
            val result = ContentAwareReducer.reduce("hello world")
            assertFalse(result.reduced)
            assertNull(result.cachePath)
            assertEquals("hello world", result.text)
        }
    }

    @Test
    fun crushesLargeJsonArrayWithStatsAndCacheRef() {
        runBlocking {    
            val items = (0 until 120).map { """{"id":$it,"status":"ok","payload":"${"v".repeat(40)}"}""" }
            val raw = """{"records":[${items.joinToString(",")}]}"""
            var saved: String? = null
            val result = ContentAwareReducer.reduce(raw, sink = ContentAwareReducer.ReversibleSink {
                saved = it; ".kitty-context/test.txt"
            })
            assertTrue(result.reduced)
            assertEquals(ContentAwareReducer.Kind.JSON, result.kind)
            assertEquals(raw, saved)
            assertEquals(".kitty-context/test.txt", result.cachePath)
            assertTrue(result.text.contains("__compacted_array"))
            assertTrue(result.text.contains("\"count\": 120") || result.text.contains("\"count\":120"))
            assertTrue(result.savedChars > 0)
        }
    }

    @Test
    fun reducesLogKeepingErrorLines() {
        runBlocking {    
            val lines = mutableListOf<String>()
            repeat(80) { lines.add("2026-01-01 10:00:$it INFO tick $it ok") }
            lines.add("2026-01-01 10:01:00 FATAL ERROR disk full")
            val raw = lines.joinToString("\n")
            val result = ContentAwareReducer.reduce(raw)
            assertTrue(result.reduced)
            assertEquals(ContentAwareReducer.Kind.LOG, result.kind)
            assertTrue(result.text.contains("disk full"))
            assertTrue(result.text.contains("ERROR/FAIL 1"))
            assertTrue(result.savedChars > 0)
        }
    }

    @Test
    fun jsonCrusherKeepsErrorAnchorsAndConstantFields() {
        runBlocking {
            val items = (0 until 100).map { i ->
                val error = if (i == 77) ""","error":"boom at line 42"""" else ""
                """{"id":$i,"status":"ok","value":$i$error}"""
            }
            val raw = """{"records":[${items.joinToString(",")}]}"""
            val result = ContentAwareReducer.reduce(raw)
            assertTrue(result.reduced)
            assertEquals(ContentAwareReducer.Kind.JSON, result.kind)
            assertTrue(result.text.contains("__compacted_array"))
            assertTrue(result.text.contains("\"status\":\"ok\"") || result.text.contains("\"status\": \"ok\""))
            assertTrue(result.text.contains("boom at line 42"))
        }
    }

    @Test
    fun mustKeepGuardAppendsMissingIdentifiers() {
        val raw = "noise ".repeat(200) + " failed at /data/app/cache/file.kt line 42 code 0xDEADBEEF AuthError --verbose"
        val compressed = "noise " + "x".repeat(50)
        val guarded = MustKeepGuard.appendIfNeeded(raw, compressed)
        assertTrue(guarded.startsWith(compressed))
        assertTrue(guarded.contains("[must-keep]"))
        assertTrue(guarded.contains("/data/app/cache/file.kt"))
        assertTrue(guarded.contains("0xDEADBEEF"))
        assertTrue(guarded.contains("--verbose"))
    }

    @Test
    fun recentPreservingStrategySplitKeepsToolAdjacentHistory() {
        val meta = RequestMetaInfo(java.time.Instant.EPOCH.toKotlinInstant())
        val messages = buildList {
            repeat(8) { add(Message.Assistant("assistant-$it", ResponseMetaInfo(java.time.Instant.EPOCH.toKotlinInstant()))) }
            add(Message.User("call tool", meta))
            add(Message.User(listOf(MessagePart.Tool.Result("t1", "bash", "ok", false)), meta))
            add(Message.User("next", meta))
            add(Message.User("last", meta))
        }
        // 若切分点落在 tool 结果上，应向前移，保证不拆散 assistant/tool 配对。
        val idx = RecentPreservingCompressionStrategy.splitIndex(messages, 3)
        assertTrue(idx < messages.size - 3)
        val split = RecentPreservingCompressionStrategy.splitIndex(messages, 4)
        assertTrue(split <= messages.size - 4)
    }

    @Test
    fun reducesCodeKeepingSignatures() {
        runBlocking {    
            val body = buildString {
                appendLine("package com.example")
                appendLine("import kotlin.collections.*")
                appendLine("class Big {")
                repeat(60) { appendLine("    private val field$it = \"${"x".repeat(30)}\"") }
                appendLine("    fun importantSignature(x: Int): String {")
                repeat(30) { appendLine("        val local$it = $it + 1") }
                appendLine("        return \"done\"")
                appendLine("    }")
                appendLine("}")
            }
            val result = ContentAwareReducer.reduce(body)
            assertTrue(result.reduced)
            assertEquals(ContentAwareReducer.Kind.CODE, result.kind)
            assertTrue(result.text.contains("fun importantSignature"))
            assertTrue(result.text.contains("lines omitted"))
        }
    }

    @Test
    fun reversibleCacheUsesContentHash() {
        runBlocking {    
            val raw = """{"a":"${"z".repeat(3000)}"}"""
            val fired = mutableListOf<String>()
            val sink = object : ContentAwareReducer.ReversibleSink {
                override suspend fun save(raw: String): String? {
                    fired.add(raw)
                    return ".kitty-context/abc.txt"
                }
            }
            val result = ContentAwareReducer.reduce(raw, sink = sink)
            assertNotNull(result.cachePath)
            assertEquals(1, fired.size)
            assertEquals(raw, fired[0])
        }
    }
}
