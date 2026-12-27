package com.kitty.agent.data.memory

import android.app.Application
import android.content.Context
import com.kitty.agent.agent.HistoryArchiveEntry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HistoryArchiveStoreTest {
    private lateinit var context: Context
    private lateinit var store: AgentMemoryStore

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("agent_memory.db")
        store = AgentMemoryStore(context)
    }

    @After
    fun tearDown() {
        store.close()
        context.deleteDatabase("agent_memory.db")
    }

    @Test
    fun archiveAndRecallAreSessionIsolatedAndRanked() {
        store.archiveHistory("s1", listOf(
            HistoryArchiveEntry(role = "user", text = "用户要求：所有输出必须使用中文，不要加 emoji"),
            HistoryArchiveEntry(role = "assistant", text = "已确认，后续按中文输出"),
            HistoryArchiveEntry(role = "user", text = "另一个话题：查询天气"),
        ))
        store.archiveHistory("s2", listOf(
            HistoryArchiveEntry(role = "user", text = "另一个会话要求中文输出"),
        ))
        // 归档不污染长期记忆表
        assertEquals(0, store.memoryCount())
        assertEquals(3, store.historyArchiveCount("s1"))
        assertEquals(1, store.historyArchiveCount("s2"))

        val hits = store.searchHistoryArchive("s1", "中文输出", 10)
        assertTrue(hits.isNotEmpty())
        assertTrue(hits.first().text.contains("中文"))
        assertFalse(hits.any { it.text.contains("另一个会话") })

        // AndroidMemoryStore 委托同样可用
        val adapter = AndroidMemoryStore(store)
        assertEquals(3, adapter.historyArchiveCount("s1"))
        assertTrue(adapter.searchHistoryArchive("s1", "天气", 5).any { it.text.contains("天气") })
    }

    @Test
    fun archiveIsCappedPerSessionAndClearable() {
        val entries = (0 until 410).map { i ->
            HistoryArchiveEntry(role = "user", text = "归档消息编号 $i 关键词marker$i")
        }
        store.archiveHistory("s1", entries)
        assertEquals(400, store.historyArchiveCount("s1"))
        // 最旧的编号 0..9 应被淘汰，最新编号 409 保留
        val all = store.searchHistoryArchive("s1", "", 400)
        assertEquals(400, all.size)
        assertFalse(all.any { it.text.contains("归档消息编号 0 ") })
        assertTrue(all.any { it.text.contains("归档消息编号 409") })

        store.clearHistoryArchive("s1")
        assertEquals(0, store.historyArchiveCount("s1"))
    }
}
