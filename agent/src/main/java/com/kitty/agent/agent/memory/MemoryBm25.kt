package com.kitty.agent.agent.memory

import kotlin.math.ln

/**
 * BM25 检索引擎与中英文混合分词器。
 *
 * 移植自开源项目 Zorv AI（Quor-a/ZorvAI，`core/search/QuroBm25.kt`，Apache-2.0），
 * 保留其算法实现并适配 KittyAgent 包名。详见 THIRD_PARTY_NOTICES.md。
 *
 * 相比「关键词包含匹配」：
 *  - 包含匹配无法排序，长记忆永远排前面（词频高但相关性低）；
 *  - 缺词（"手机" 对 "电话号码"）与多词（"今天天气"）场景表现差；
 *  - BM25 同时考虑词频饱和度与文档长度归一化，是信息检索的经典最优解。
 *
 * 中文走 bigram + 单字，英文走小写词，**不需要内置词典**，对专有名词、新词、中英混排天然可用。
 */

/** 检索命中结果。 */
data class Bm25Hit(
    val id: String,
    /** BM25 相关性得分，越大越相关。 */
    val score: Float,
    val snippet: String,
    val matchedTerms: List<String>,
)

/** 中英文混合分词器：连续 ASCII 词转小写；CJK 连续段输出单字 + bigram。 */
object MemoryBm25Tokenizer {

    private val CJK_RANGE = Regex("""[一-鿿㐀-䶿]""")

    fun tokenize(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val out = ArrayList<String>(text.length)
        val sb = StringBuilder()

        fun flushLatin() {
            if (sb.isNotBlank()) {
                out.add(sb.toString().lowercase())
                sb.clear()
            }
        }

        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (isCjk(c)) {
                flushLatin()
                val start = i
                while (i < text.length && isCjk(text[i])) i++
                out.addAll(tokenizeCjk(text.substring(start, i)))
            } else if (c.isLetterOrDigit() && c.code < 128) {
                sb.append(c)
                i++
            } else {
                flushLatin()
                i++
            }
        }
        flushLatin()
        return out
    }

    private fun tokenizeCjk(seg: String): List<String> {
        val chars = seg.toList()
        if (chars.size == 1) return listOf(chars[0].toString())
        val out = ArrayList<String>(chars.size * 2)
        for (ch in chars) out.add(ch.toString())
        for (k in 0 until chars.size - 1) out.add("${chars[k]}${chars[k + 1]}")
        return out
    }

    private fun isCjk(c: Char): Boolean = CJK_RANGE.matches(c.toString())
}

/**
 * BM25 索引（非线程安全，调用方自行保证临界区）。
 *
 * @param k1 词频饱和度参数（默认 1.5）。
 * @param b 长度归一化参数（默认 0.75）。
 */
class MemoryBm25(
    private val k1: Float = 1.5f,
    private val b: Float = 0.75f,
) {
    private val documents = LinkedHashMap<String, String>()
    private val termFreqs = LinkedHashMap<String, HashMap<String, Int>>()
    private val docLengths = LinkedHashMap<String, Int>()
    private val docFreqs = HashMap<String, Int>()
    private var avgDocLengthCache: Float = -1f

    val documentCount: Int get() = documents.size

    /** 索引（或覆盖更新）一篇文档；相同 id 重复调用会先移除旧索引，避免统计漂移。 */
    fun index(id: String, text: String) {
        if (id.isBlank()) return
        if (documents.containsKey(id)) unindex(id)

        val tokens = MemoryBm25Tokenizer.tokenize(text)
        val tf = HashMap<String, Int>()
        for (t in tokens) tf[t] = (tf[t] ?: 0) + 1

        documents[id] = text
        termFreqs[id] = tf
        docLengths[id] = tokens.size
        for (term in tf.keys) docFreqs[term] = (docFreqs[term] ?: 0) + 1
        avgDocLengthCache = -1f
    }

    fun indexAll(items: List<Pair<String, String>>) {
        items.forEach { (id, text) -> index(id, text) }
    }

    fun unindex(id: String) {
        val tf = termFreqs.remove(id) ?: run {
            documents.remove(id)
            docLengths.remove(id)
            return
        }
        for (term in tf.keys) {
            val n = (docFreqs[term] ?: 0) - 1
            if (n <= 0) docFreqs.remove(term) else docFreqs[term] = n
        }
        documents.remove(id)
        docLengths.remove(id)
        avgDocLengthCache = -1f
    }

    fun clear() {
        documents.clear()
        termFreqs.clear()
        docLengths.clear()
        docFreqs.clear()
        avgDocLengthCache = -1f
    }

    private val avgDocLength: Float
        get() {
            if (avgDocLengthCache < 0f) {
                avgDocLengthCache = if (docLengths.isEmpty()) 0f
                else docLengths.values.sum().toFloat() / docLengths.size
            }
            return avgDocLengthCache
        }

    /** 返回按 BM25 得分降序的前 [topK] 条。 */
    fun search(query: String, topK: Int = 10, minScore: Float = 0f): List<Bm25Hit> {
        val queryTerms = MemoryBm25Tokenizer.tokenize(query).distinct()
        if (queryTerms.isEmpty() || documents.isEmpty()) return emptyList()

        val n = documents.size.toFloat()
        val avgdl = avgDocLength.coerceAtLeast(1f)

        val hits = ArrayList<Bm25Hit>()
        for ((id, tf) in termFreqs) {
            val dl = (docLengths[id] ?: 0).toFloat()
            var score = 0f
            val matched = ArrayList<String>()

            for (term in queryTerms) {
                val f = tf[term] ?: continue
                val df = docFreqs[term] ?: 0
                val idf = ln(1f + (n - df + 0.5f) / (df + 0.5f))
                val denom = f + k1 * (1f - b + b * (dl / avgdl))
                score += idf * (f * (k1 + 1f)) / denom
                matched.add(term)
            }

            if (score > minScore && matched.isNotEmpty()) {
                hits.add(
                    Bm25Hit(
                        id = id,
                        score = score,
                        snippet = buildSnippet(documents[id].orEmpty(), matched),
                        matchedTerms = matched.distinct(),
                    ),
                )
            }
        }
        return hits.sortedByDescending { it.score }.take(topK)
    }

    private fun buildSnippet(text: String, matched: List<String>, window: Int = 120): String {
        if (text.length <= window) return text.replace('\n', ' ')
        var bestIdx = -1
        for (term in matched) {
            val idx = text.indexOf(term, ignoreCase = true)
            if (idx >= 0 && (bestIdx < 0 || idx < bestIdx)) bestIdx = idx
        }
        return if (bestIdx < 0) {
            text.take(window).replace('\n', ' ')
        } else {
            val start = (bestIdx - window / 3).coerceAtLeast(0)
            val end = (start + window).coerceAtMost(text.length)
            val prefix = if (start > 0) "…" else ""
            val suffix = if (end < text.length) "…" else ""
            prefix + text.substring(start, end).replace('\n', ' ') + suffix
        }
    }
}

/** 便捷入口：给定文档列表一次性检索，无需手动维护索引实例。 */
fun bm25Search(
    documents: List<Pair<String, String>>,
    query: String,
    topK: Int = 10,
    minScore: Float = 0f,
): List<Bm25Hit> {
    val engine = MemoryBm25()
    engine.indexAll(documents)
    return engine.search(query, topK, minScore)
}
