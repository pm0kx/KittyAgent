package com.kitty.agent.agent.context

/**
 * 内容感知归约层（自研能力层，零 LLM 成本、可逆）。
 *
 * 背景：Koog 6 种官方 HistoryCompressionStrategy 都是「按位置/时间/概念」驱动的
 * LLM 摘要，不区分工具输出是 JSON、代码还是日志，也不做结构化压缩。本层补上
 * headroom/sqz 路线的内容感知部分，作为组合压缩管线的第一道：
 *
 *   1. ContentRouter 按内容形态路由到 [JsonCrusher] / [CodeReducer] / [LogReducer]；
 *   2. 结构化折叠（JSON 字段统计 + 代表样本、代码保留签名与关键行、日志头尾 + 错误行）；
 *   3. 原文按内容哈希落工作区 `.kitty-context/` 可逆缓存，上下文附引用路径，
 *      模型需要全文时用 read_file 按路径取回，避免摘要幻觉导致的不可逆信息丢失。
 *
 * 只处理超长工具输出（默认 >= [DEFAULT_MIN_CHARS]），短输出原样返回，零开销。
 */
object ContentAwareReducer {

    const val CACHE_DIR = ".kitty-context"
    const val DEFAULT_MIN_CHARS = 2_400
    const val DEFAULT_MAX_CHARS = 3_200

    enum class Kind { JSON, CODE, LOG, PLAIN }

    data class Result(
        val text: String,
        val kind: Kind,
        /** 是否发生了归约（false 时 text 与原文相同）。 */
        val reduced: Boolean,
        /** 可逆缓存相对路径；未归约时为 null。 */
        val cachePath: String? = null,
        val originalChars: Int = 0,
        val reducedChars: Int = 0,
    ) {
        val savedChars: Int get() = (originalChars - reducedChars).coerceAtLeast(0)
    }

    /** 内容类型路由：先看结构特征，再看行级特征，兜底纯文本。 */
    fun detect(raw: String): Kind {
        val trimmed = raw.trim()
        if (trimmed.length < 40) return Kind.PLAIN
        if ((trimmed.startsWith("{") && trimmed.endsWith("}")) ||
            (trimmed.startsWith("[") && trimmed.endsWith("]"))
        ) {
            if (AgentJsonCompat.parseElementOrNull(trimmed) != null) return Kind.JSON
        }
        val lines = trimmed.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.size >= 4) {
            val codeHits = lines.count { isCodeLine(it) }
            if (codeHits >= 3 && codeHits.toDouble() / lines.size >= 0.25) return Kind.CODE
            val logHits = lines.count { isLogLine(it) }
            if (logHits >= 3 && logHits.toDouble() / lines.size >= 0.35) return Kind.LOG
        }
        return Kind.PLAIN
    }

    /**
     * 归约一段工具输出。只做纯文本计算，不写盘；落盘由 [ReversibleSink] 在调用侧完成，
     * 便于单测与 VFS 解耦。
     */
    suspend fun reduce(
        raw: String,
        minChars: Int = DEFAULT_MIN_CHARS,
        maxChars: Int = DEFAULT_MAX_CHARS,
        sink: ReversibleSink? = null,
    ): Result {
        if (raw.length < minChars) {
            return Result(raw, detect(raw), reduced = false, originalChars = raw.length, reducedChars = raw.length)
        }
        val kind = detect(raw)
        val body = when (kind) {
            Kind.JSON -> JsonCrusher.crush(raw, maxChars)
            Kind.CODE -> CodeReducer.reduce(raw, maxChars)
            Kind.LOG -> LogReducer.reduce(raw, maxChars)
            Kind.PLAIN -> TextReducer.reduce(raw, maxChars)
        }
        if (body.length >= raw.length * 0.9) {
            // 归约收益不足 10%，保留原文，避免为了省一点 token 丢失结构。
            return Result(raw, kind, reduced = false, originalChars = raw.length, reducedChars = raw.length)
        }
        // must-keep 保护：把被折叠掉的关键标识符（路径/错误码/hex/大写标识符）追加回来。
        val guarded = MustKeepGuard.appendIfNeeded(raw, body)
        if (guarded.length >= raw.length * 0.95) {
            return Result(raw, kind, reduced = false, originalChars = raw.length, reducedChars = raw.length)
        }
        val finalBody = guarded
        val cachePath = sink?.save(raw)
        val header = buildString {
            append("[content-aware compaction: ${kind.name}] ")
            append("${raw.length} → ${finalBody.length} chars; original cached")
            if (cachePath != null) append(" at $cachePath (use read_file to retrieve full text)")
        }
        val finalText = "$header\n$finalBody"
        return Result(
            text = finalText,
            kind = kind,
            reduced = true,
            cachePath = cachePath,
            originalChars = raw.length,
            reducedChars = finalText.length,
        )
    }

    private fun isCodeLine(line: String): Boolean {
        if (Regex("^(import |package |from .* import |#include |using |def |fun |class |interface |object |struct |enum |public |private |protected |internal |static |async |const |let |var |return |if |for |while |try |catch |function |export |@\\w+)").containsMatchIn(line)) return true
        if (Regex("[{};]=>|\\(\\)").containsMatchIn(line)) return true
        return false
    }

    private fun isLogLine(line: String): Boolean =
        Regex("\\b(INFO|WARN|WARNING|ERROR|FATAL|DEBUG|TRACE|SEVERE|Exception|Error|at [\\w.$]+\\(|\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}:\\d{2})\\b").containsMatchIn(line)

    /** 可逆缓存写入口，由调用侧用工作区 VFS 实现。 */
    fun interface ReversibleSink {
        /** 保存原文并返回相对路径；写入失败可返回 null（退化为不可逆折叠）。 */
        suspend fun save(raw: String): String?
    }
}

/** 避免 context 包与 agent.util.AgentJson 的循环依赖，仅暴露所需两个方法。 */
internal object AgentJsonCompat {
    private val json = kotlinx.serialization.json.Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parseElementOrNull(raw: String): kotlinx.serialization.json.JsonElement? = try {
        json.parseToJsonElement(raw)
    } catch (_: Exception) {
        null
    }
}
