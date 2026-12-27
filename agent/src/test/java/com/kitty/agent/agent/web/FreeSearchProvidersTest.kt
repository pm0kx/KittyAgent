package com.kitty.agent.agent.web

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * 免 Key Provider 适配器测试（移植自 Kelivo/RikkaHub 的行为契约）：
 * 本地 HTTP 服务器替代真实端点，验证请求路径、响应解析与降级语义。
 */
class FreeSearchProvidersTest {

    /** 起一个只响应一次请求的本地 HTTP 服务器，返回其根 URL；status 可指定非 200 语义。 */
    private fun withServer(
        body: String,
        contentType: String = "application/json; charset=UTF-8",
        status: String = "200 OK",
        block: suspend (String) -> Unit,
    ): Unit = runBlocking {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val worker = thread(name = "free-provider-test") {
            runCatching {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) {
                        // 消费请求头
                    }
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    val head = "HTTP/1.1 $status\r\nContent-Type: $contentType\r\n" +
                        "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().apply {
                        write(head.toByteArray(Charsets.ISO_8859_1))
                        write(bytes)
                        flush()
                    }
                }
            }
        }
        try {
            block("http://127.0.0.1:${server.localPort}")
        } finally {
            server.close()
            worker.join(2000)
        }
    }

    private val client = OkHttpClient()

    @Test
    fun keenableSearchParsesResultsWithFieldFallbacks() = runBlocking {
        val json = """
            {"id":"x","query":"q","mode":"pro","results":[
              {"id":"1","title":"Kotlin docs","url":"https://kotlinlang.org","snippet":"coroutines"},
              {"id":"2","title":"Only link","link":"https://example.com","content":"fallback snippet"}
            ]}
        """.trimIndent()
        withServer(json) { base ->
            val items = KeenableProvider(client, base).search("kotlin coroutines", 3)
            assertEquals(2, items.size)
            assertEquals("Kotlin docs", items[0].title)
            assertEquals("https://kotlinlang.org", items[0].url)
            assertEquals("coroutines", items[0].snippet)
            // Kelivo 字段兜底：link 与 content
            assertEquals("https://example.com", items[1].url)
            assertEquals("fallback snippet", items[1].snippet)
        }
    }

    @Test
    fun keenableFetchParsesContent() = runBlocking {
        val json = """
            {"id":"f","url":"https://example.com/","title":"Example Domain","content":"Hello page","truncated":false}
        """.trimIndent()
        withServer(json) { base ->
            val page = KeenableProvider(client, base).fetch("https://example.com", 2000)!!
            assertEquals("Example Domain", page.title)
            assertTrue(page.content.contains("Hello page"))
        }
    }

    @Test
    fun keenableSearchHttpErrorThrowsForFallback() = runBlocking {
        withServer("""{"error":"rate limited"}""", status = "429 Too Many Requests") { base ->
            val error = runCatching { KeenableProvider(client, base).search("q", 3) }.exceptionOrNull()
            assertTrue("HTTP 错误应抛出以便降级：$error", error != null)
        }
    }

    @Test
    fun bingLocalParsesBAlgoResults() = runBlocking {
        val html = """
            <html><body><ol>
            <li class="b_algo"><h2><a href="https://www.bing.com/ck/a?u=a1aHR0cHM6Ly9rb3RsaW5sYW5nLm9yZw==">Kotlin <strong>docs</strong></a></h2>
              <div class="b_caption"><p>Kotlin language site</p></div></li>
            <li class="b_algo"><h2><a href="https://github.com/Kotlin/kotlinx.coroutines">kotlinx.coroutines</a></h2>
              <p>Library for coroutine support</p></li>
            </ol></body></html>
        """.trimIndent()
        withServer(html, contentType = "text/html; charset=UTF-8") { base ->
            val items = BingLocalProvider(client, base).search("kotlin", 5)
            assertEquals(2, items.size)
            // decodeBingUrl：a1 前缀 base64 解码 → https://kotlinlang.org
            assertEquals("https://kotlinlang.org", items[0].url)
            assertEquals("https://github.com/Kotlin/kotlinx.coroutines", items[1].url)
            assertTrue(items[0].snippet.contains("Kotlin language site"))
        }
    }

    @Test
    fun bingLocalRejects202ChallengeForFallback() = runBlocking {
        withServer("challenge page", contentType = "text/html", status = "202 Accepted") { base ->
            val error = runCatching { BingLocalProvider(client, base).search("q", 5) }.exceptionOrNull()
            assertTrue("202 challenge 应抛出以便降级：$error", error != null)
        }
    }

    @Test
    fun jinaReaderParsesTitleLine() = runBlocking {
        val md = "Title: Example Domain\n\nURL Source: https://example.com\n\nMarkdown Content:\nHello jina"
        withServer(md, contentType = "text/plain; charset=UTF-8") { base ->
            val page = JinaReaderProvider(client, base).fetch("https://example.com", 1000)!!
            assertEquals("Example Domain", page.title)
            assertTrue(page.content.contains("Hello jina"))
        }
    }

    @Test
    fun freeChainOrderPrefersSelectedEngine() {
        val tools = WebTools()
        val order = tools.freeChainOrderForTest("keenable")
        assertEquals(SearchProviders.KEENABLE, order[0].id)
        val defaultOrder = tools.freeChainOrderForTest("")
        assertEquals("未选择时默认 Bing 抓取优先", SearchProviders.BING_LOCAL, defaultOrder[0].id)
    }
}
