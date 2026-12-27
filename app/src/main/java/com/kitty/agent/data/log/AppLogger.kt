package com.kitty.agent.data.log

import android.content.Context
import android.util.Log
import com.kitty.agent.agent.AgentTrace
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.max

/**
 * 应用内持久化日志器，用于问题与异常定位。
 *
 * 设计目标：
 * - 日志落盘到 app 私有目录 filesDir/logs/，无需任何存储权限，用户可在「设置-关于」内查看/分享。
 * - 按天滚动 + 单文件大小上限 + 保留天数上限，避免无限增长。
 * - 写入线程安全，短消息同步落盘（崩溃前尽量保全）。
 * - 敏感信息（API Key / Bearer token / sk- 密钥）脱敏后才落盘。
 * - 同时镜像到 logcat，便于 adb 抓包。
 */
object AppLogger {
    enum class Level(val short: String) {
        DEBUG("D"), INFO("I"), WARN("W"), ERROR("E"),
    }

    private const val LOG_DIR = "logs"
    private const val MAX_FILE_BYTES = 2L * 1024 * 1024 // 单文件 2MB
    private const val MAX_KEEP_FILES = 7
    private const val CAT = "KittyLog"

    private val lock = Any()
    private var dir: File? = null
    private var currentDay = ""
    private var currentFile: File? = null
    private val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    /** 必须在 Application.onCreate 早期调用。 */
    fun install(context: Context) {
        synchronized(lock) {
            try {
                val d = File(context.applicationContext.filesDir, LOG_DIR)
                if (!d.exists()) d.mkdirs()
                dir = d
                currentFile = null
                currentDay = ""
                pruneOldFiles()
                Log.i(CAT, "日志目录已初始化: ${d.absolutePath}")
            } catch (e: Throwable) {
                // 日志设施自身绝不能让 App 崩溃
                Log.w(CAT, "日志目录初始化失败: ${e.message}")
            }
        }
    }

    fun d(tag: String, msg: String) = log(Level.DEBUG, tag, msg, null, singleLine = true)
    fun i(tag: String, msg: String) = log(Level.INFO, tag, msg, null, singleLine = true)
    fun w(tag: String, msg: String, throwable: Throwable? = null) =
        log(Level.WARN, tag, msg, throwable, singleLine = true)
    fun e(tag: String, msg: String, throwable: Throwable? = null) =
        log(Level.ERROR, tag, msg, throwable, singleLine = true)

    /** 仅在刻意构造多行结构化报告（如崩溃报告）时使用，保留原始换行。 */
    fun eMultiline(tag: String, msg: String) =
        log(Level.ERROR, tag, msg, null, singleLine = false)

    private fun log(level: Level, tag: String, rawMsg: String, throwable: Throwable?, singleLine: Boolean) {
        // 脱敏后统一压成单行：换行/制表等控制字符会破坏「一行一条」的日志格式，影响查看。
        // 异常堆栈（throwable）仍单独按原样追加，保留完整定位信息。
        val safe = redact(rawMsg)
        val msg = if (singleLine) AgentTrace.oneLine(safe) else safe
        // 镜像到 logcat
        when (level) {
            Level.DEBUG -> Log.d("$CAT/$tag", msg)
            Level.INFO -> Log.i("$CAT/$tag", msg)
            Level.WARN -> Log.w("$CAT/$tag", msg, throwable)
            Level.ERROR -> Log.e("$CAT/$tag", msg, throwable)
        }
        val d = dir ?: return
        val ts = synchronized(timeFormat) { timeFormat.format(java.util.Date()) }
        val head = buildString {
            append(ts).append(' ').append('[').append(level.short).append(']')
            append('[').append(tag).append(']').append(' ').append(msg).append('\n')
        }
        val stack = throwable?.let { android.util.Log.getStackTraceString(it) }
        synchronized(lock) {
            try {
                val file = resolveFile(d)
                file.appendText(head)
                if (stack != null && stack.isNotBlank()) file.appendText(stack + "\n")
            } catch (_: IOException) {
                // 磁盘满 / 目录被删：忽略，绝不影响业务
            } catch (_: Throwable) {
            }
        }
    }

    private fun resolveFile(d: File): File {
        val day = synchronized(dayFormat) { dayFormat.format(java.util.Date()) }
        var file = currentFile
        if (file == null || day != currentDay || !file.exists() || file.length() >= MAX_FILE_BYTES) {
            val name = if (day == currentDay && file != null) {
                "app-$day-${System.currentTimeMillis()}.log"
            } else {
                "app-$day.log"
            }
            file = File(d, name)
            currentFile = file
            currentDay = day
        }
        if (!file.exists()) file.createNewFile()
        return file
    }

    private fun pruneOldFiles() {
        val d = dir ?: return
        try {
            val files = d.listFiles { f -> f.isFile && f.name.startsWith("app-") && f.name.endsWith(".log") }
                ?.toList().orEmpty()
            if (files.size > MAX_KEEP_FILES) {
                files.sortedBy { it.lastModified() }
                    .take(max(0, files.size - MAX_KEEP_FILES))
                    .forEach { runCatching { it.delete() } }
            }
        } catch (_: Throwable) {
        }
    }

    /** 读取全部日志（最新在后），最多 maxBytes 字节，用于查看/分享。 */
    fun readAll(maxBytes: Int = 2 * 1024 * 1024): String {
        val d = dir ?: return "(日志尚未初始化)"
        return synchronized(lock) {
            try {
                val files = d.listFiles { f -> f.isFile && f.name.startsWith("app-") && f.name.endsWith(".log") }
                    ?.sortedBy { it.lastModified() }.orEmpty()
                val sb = StringBuilder()
                var remaining = maxBytes
                for (file in files) {
                    if (remaining <= 0) break
                    val bytes = file.readBytes()
                    val take = bytes.size.coerceAtMost(remaining)
                    sb.append(String(bytes, bytes.size - take, take, Charsets.UTF_8))
                    remaining -= take
                }
                if (sb.isEmpty()) "(暂无日志)" else sb.toString()
            } catch (e: Throwable) {
                "(读取日志失败: ${e.message})"
            }
        }
    }

    fun logFileCount(): Int {
        val d = dir ?: return 0
        return d.listFiles { f -> f.isFile && f.name.startsWith("app-") && f.name.endsWith(".log") }?.size ?: 0
    }

    /** 单个日志文件的元信息，供查看页列出并切换。 */
    data class LogFileInfo(val name: String, val sizeBytes: Long, val lastModified: Long)

    /** 列出全部日志文件（最新在前），供查看页下拉切换。 */
    fun logFiles(): List<LogFileInfo> {
        val d = dir ?: return emptyList()
        return synchronized(lock) {
            d.listFiles { f -> isLogFileName(f.name) && f.isFile }
                ?.sortedByDescending { it.lastModified() }
                ?.map { LogFileInfo(it.name, it.length(), it.lastModified()) }
                .orEmpty()
        }
    }

    /** 按文件名读取单个日志（防路径越界，仅允许 app-*.log）。 */
    fun readFile(name: String, maxBytes: Int = 2 * 1024 * 1024): String {
        val d = dir ?: return "(日志尚未初始化)"
        if (!isLogFileName(name)) return "(非法日志文件名)"
        return synchronized(lock) {
            try {
                val file = File(d, name)
                if (!file.isFile) "(日志文件不存在)"
                else {
                    val bytes = file.readBytes()
                    val take = bytes.size.coerceAtMost(maxBytes)
                    if (take <= 0) "" else String(bytes, bytes.size - take, take, Charsets.UTF_8)
                }
            } catch (e: Throwable) {
                "(读取日志失败: ${e.message})"
            }
        }
    }

    /** 按文件名取得日志文件本身（供分享指定文件，防越界）。 */
    fun logFileByName(name: String): File? {
        val d = dir ?: return null
        if (!isLogFileName(name)) return null
        return synchronized(lock) {
            val f = File(d, name)
            if (f.isFile) f else null
        }
    }

    private fun isLogFileName(name: String): Boolean =
        name.startsWith("app-") && name.endsWith(".log") &&
            name.none { it == '/' || it == '\\' || it.isISOControl() }

    /**
     * 清理日志。[keepLatest] 为 true 时保留最新的一份日志文件，其余全部删除；
     * false 时删除全部日志文件（含当前正在写入的一份）。
     */
    fun clear(keepLatest: Boolean = true) {
        val d = dir ?: return
        synchronized(lock) {
            try {
                val files = d.listFiles { f -> f.isFile && isLogFileName(f.name) }
                    ?.sortedByDescending { it.lastModified() }.orEmpty()
                val kept = files.firstOrNull()?.takeIf { keepLatest }
                // 删除除最新一份外的全部日志文件（keepLatest=false 时全部删除）
                (if (keepLatest) files.drop(1) else files).forEach { runCatching { it.delete() } }
                // 若当前写入句柄指向被删除的文件，重置以便下次新建
                if (currentFile != null && currentFile != kept) {
                    currentFile = null
                    currentDay = ""
                }
            } catch (_: Throwable) {
            }
        }
    }

    /** 提供日志文件供系统分享（FileProvider 路径）。 */
    fun latestLogFile(): File? {
        val d = dir ?: return null
        return synchronized(lock) {
            d.listFiles { f -> f.isFile && f.name.startsWith("app-") && f.name.endsWith(".log") }
                ?.maxByOrNull { it.lastModified() }
        }
    }

    /**
     * 脱敏：密钥 / 密码 / 手机号 / 身份证 / 证件号 / 令牌等敏感信息。
     * 只做保守替换，尽量不误伤普通文本；所有日志落盘前都会经过这里。
     */
    fun redact(input: String): String {
        if (input.isEmpty()) return input
        var out = input

        // 1) Bearer <token>
        out = Regex("(?i)(Bearer\\s+)[A-Za-z0-9._\\-]+").replace(out, "$1<redacted>")
        // 2) OpenAI 风格 sk- / sk-proj- 密钥
        out = Regex("sk-(?:proj-)?[A-Za-z0-9._\\-]{8,}").replace(out, "sk-<redacted>")
        // 3) 键值赋值：api_key / apiKey / apikey / token / secret / authorization /
        //    password / passwd / pwd / access_key / private_key 等（JSON / query / 等号 / 冒号）
        out = Regex(
            "(?i)((api[_-]?key|access[_-]?key|secret[_-]?key|private[_-]?key|token|authorization|secret|password|passwd|pwd|credential)[\"'\\s:=]+)([^\"'\\s,;&}]{3,})",
        ).replace(out) { m -> m.groupValues[1] + "<redacted>" }
        // 4) URL query 参数 key=xxx / apikey=xxx / token=xxx
        out = Regex("(?i)([?&](api[_-]?key|key|token|secret|password|pwd)=)([^&#\\s]+)")
            .replace(out) { m -> m.groupValues[1] + "<redacted>" }

        // 5) 中国大陆手机号（11 位，1 开头），前后必须是非数字边界，避免误伤更长的数字串
        out = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)").replace(out, "<phone>")
        // 6) 身份证号（18 位，末位可为 X），独立成词时才替换
        out = Regex("(?<![0-9A-Za-z])[1-9]\\d{5}(?:19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}[0-9Xx](?![0-9A-Za-z])")
            .replace(out, "<idcard>")
        // 7) 通用证件号标签赋值：id_card / idcard / passport / license / 证件号 等
        out = Regex(
            "(?i)((id[_-]?card|idcard|passport|license|identity[_-]?no|证件号|身份证)[\"'\\s:=]+)([A-Za-z0-9]{6,})",
        ).replace(out) { m -> m.groupValues[1] + "<redacted>" }

        return out
    }
}
