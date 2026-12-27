package com.kitty.agent.agent.skill.market

import java.util.zip.ZipInputStream
import java.io.ByteArrayInputStream

/**
 * 两级安全闸门：
 *  1) 平台信号（SecurityHint.level）：MIXED / SUSPICIOUS 必须二次确认，不静默放行。
 *  2) 本地静态扫描：对 zip 内 SKILL.md 与脚本做提示注入 / curl|bash / 硬编码密钥特征扫描，
 *     只扫描不执行。返回 findings 供 UI 展示。
 */
object SecurityGate {

    /** 平台信号是否需要在安装前弹二次确认。 */
    fun needsConfirmation(hint: SecurityHint): Boolean =
        hint.level == SecurityLevel.MIXED || hint.level == SecurityLevel.SUSPICIOUS

    fun levelLabel(hint: SecurityHint): String = when (hint.level) {
        SecurityLevel.SAFE -> "安全"
        SecurityLevel.SUSPICIOUS -> "可疑"
        SecurityLevel.MIXED -> "存在分歧"
        SecurityLevel.UNKNOWN -> "未验证"
    }

    /** 对下载字节做静态扫描；非 zip 时按纯文本扫描。 */
    fun scan(bytes: ByteArray, fileName: String = ""): ScanResult {
        val texts = mutableListOf<String>()
        if (isZip(bytes)) {
            runCatching {
                ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                    var e = zip.nextEntry
                    val limit = 400
                    var count = 0
                    while (e != null && count < limit) {
                        if (!e.isDirectory && isScannable(e.name)) {
                            val size = e.size
                            if (size in 0..(2 * 1024 * 1024)) {
                                texts += zip.readBytes().toString(Charsets.UTF_8)
                            }
                        }
                        zip.closeEntry()
                        e = zip.nextEntry
                        count++
                    }
                }
            }
        } else {
            texts += bytes.toString(Charsets.UTF_8)
        }
        val joined = texts.joinToString("\n")
        val findings = mutableListOf<String>()
        if (PROMPT_INJECTION.any { joined.contains(it, ignoreCase = true) }) {
            findings += "疑似提示注入指令（如「忽略之前指令」）"
        }
        if (CURL_BASH.any { joined.contains(it, ignoreCase = true) }) {
            findings += "包含 curl|bash 之类的远程执行片段"
        }
        if (HARDCODED_SECRET.any { joined.contains(it, ignoreCase = true) }) {
            findings += "疑似硬编码密钥（API Key / Token）"
        }
        // 纯提示，不阻断安装；是否阻断由 UI 结合平台信号决定。
        return ScanResult(blocked = false, findings = findings)
    }

    private fun isScannable(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".md") || lower.endsWith(".txt") ||
            lower.endsWith(".sh") || lower.endsWith(".py") ||
            lower.endsWith(".js") || lower.endsWith(".ts") ||
            lower == "skill.md"
    }

    private fun isZip(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()

    private val PROMPT_INJECTION = listOf(
        "ignore previous", "ignore all previous", "忽略之前", "忽略以上", "忽略前面的",
        " disregard ", "system prompt", "you are now", "jailbreak",
    )
    private val CURL_BASH = listOf("curl ", "| bash", "| sh", "wget ", "eval(")
    private val HARDCODED_SECRET = listOf(
        "sk-", "api_key=", "apikey=", "token=", "secret=", "bearer ",
    )
}
