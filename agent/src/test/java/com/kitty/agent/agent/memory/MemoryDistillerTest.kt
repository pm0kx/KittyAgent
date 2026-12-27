package com.kitty.agent.agent.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryDistillerTest {

    @Test
    fun parsesFencedJsonWithAllKinds() {
        val raw = """
            ```json
            {"memories":[
              {"text":"用户现在住在上海","kind":"semantic","key":"current_city","title":"现居城市"},
              {"text":"昨天评审会通过了方案","kind":"episodic"},
              {"text":"发版前总是先跑单元测试","kind":"procedural","tags":["release"]}
            ]}
            ```
        """.trimIndent()
        val out = MemoryDistiller.parse(raw)
        assertEquals(3, out.size)
        assertEquals("current_city", out[0].key)
        assertEquals("semantic", out[0].kind)
        assertEquals("episodic", out[1].kind)
        assertEquals("procedural", out[2].kind)
        assertEquals(listOf("release"), out[2].tags)
    }

    @Test
    fun toleratesLeadingCommentaryAndEmptyResult() {
        assertTrue(MemoryDistiller.parse("Here you go: {\"memories\":[]}").isEmpty())
        assertTrue(MemoryDistiller.parse("no json at all").isEmpty())
        assertTrue(MemoryDistiller.parse("").isEmpty())
    }

    @Test
    fun filtersInvalidLengthAndWorkingKind() {
        val raw = """
            {"memories":[
              {"text":"短","kind":"semantic"},
              {"text":"临时草稿待办","kind":"working"},
              {"text":"其实用户不是住北京而是住上海","kind":"episodic","key":"event:20261224"}
            ]}
        """.trimIndent()
        val out = MemoryDistiller.parse(raw)
        assertEquals(1, out.size)
        assertTrue(out[0].text.contains("不是住北京"))
        assertEquals("event:20261224", out[0].key)
    }

    @Test
    fun capsItemCount() {
        val items = (1..12).joinToString(",") {
            "{\"text\":\"稳定事实编号$it 内容足够长\",\"kind\":\"semantic\"}"
        }
        assertEquals(MemoryDistiller.MAX_ITEMS, MemoryDistiller.parse("{\"memories\":[$items]}").size)
    }

    @Test
    fun promptIncludesConversationAndExisting() {
        val user = MemoryDistiller.userPrompt("用户说：我一般周五不排会", listOf("用户偏好英文注释"))
        assertTrue(user.contains("我一般周五不排会"))
        assertTrue(user.contains("用户偏好英文注释"))
        assertTrue(MemoryDistiller.systemPrompt().contains("current_city"))
        // 提炼输出语言必须跟随对话主语言（中文对话 → 中文记忆），防止小模型全英输出。
        assertTrue(MemoryDistiller.systemPrompt().contains("DOMINANT language"))
    }
}
