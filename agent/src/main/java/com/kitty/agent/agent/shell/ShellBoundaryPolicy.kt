package com.kitty.agent.agent.shell

import java.io.File

/**
 * P3-3 执行沙箱边界（纯 JVM、确定性静态策略）。
 *
 * 在 Shell / Skill 脚本真正交给解释器之前做两层约束：
 * 1. 命令三层分级：
 *    - [CommandClass.ALLOW] 只读低危（ls/cat/grep/... 且无重定向/命令替换/写标志）→ 只读模式下直接放行，ASK 下免审批；
 *    - [CommandClass.AUDIT] 写操作 / 解释执行 / 含重定向等 → 走现有 ToolPolicy 与 ASK 审批；
 *    - [CommandClass.BLOCK] 提权、挂载、块设备、破坏性根操作、管道直译等 → **无论审批结果一律拒绝**。
 * 2. 工作目录边界：解析 `..` 与符号链接（canonicalFile），要求命令中的路径访问落在
 *    workspace root 内；越界按 [CommandClass.BLOCK] 处理。仅豁免空设备与系统解释器路径。
 *
 * 本策略是「纵深防御」而非进程/文件系统隔离（Android 无 chroot/seccomp 能力）：
 * 它把高危行为从「依赖模型自觉 + 提示词」提升为「不依赖审批的确定性硬拦截」。
 */
object ShellBoundaryPolicy {

    enum class CommandClass { ALLOW, AUDIT, BLOCK }

    data class Decision(
        val commandClass: CommandClass,
        /** 拦截或降级的简短类别，仅供日志/trace/用户提示，不回显敏感参数全文。 */
        val reason: String = "",
    ) {
        val blocked: Boolean get() = commandClass == CommandClass.BLOCK
        val autoAllowReadOnly: Boolean get() = commandClass == CommandClass.ALLOW
    }

    /** 只读低危命令白名单。范围保守，宁可归入 AUDIT 走审批，也不误放行写能力。 */
    private val READ_ONLY_COMMANDS: Set<String> = setOf(
        "ls", "cat", "head", "tail", "wc", "pwd", "stat", "echo", "printf",
        "grep", "egrep", "fgrep", "find", "sort", "uniq", "cut", "tr", "diff",
        "file", "readlink", "basename", "dirname", "date", "uname", "id", "whoami",
        "env", "test", "true", "false", "du", "df", "free", "ps", "which", "whereis",
        "cmp", "md5sum", "sha256sum", "sha1sum", "nl", "rev", "tac", "seq",
    )

    /** 硬拦截命令：提权 / 挂载 / 块设备 / 内核参数 / 系统电源 / 强制覆盖。 */
    private val BLOCK_COMMANDS: Set<String> = setOf(
        "su", "sudo", "doas", "chroot", "mount", "umount", "reboot", "shutdown",
        "poweroff", "halt", "dd", "mkfs", "mkfs.ext4", "mkfs.fat", "fdisk", "parted",
        "insmod", "rmmod", "modprobe", "sysctl", "setenforce", "swapon", "swapoff",
        "iptables", "ip6tables", "nft", "systemctl", "service", "chattr", "lsattr",
        "mknod", "losetup", "pivot_root", "unshare", "nsenter",
    )

    /** 只读白名单命令中出现这些标志即视为写操作，降级 AUDIT。 */
    private val WRITE_FLAGS: Set<String> = setOf(
        "-i", "--in-place", "-delete", "--delete", "-exec", "-execdir", "-ok", "-okdir",
        "-fdelete", "-deleteall", "--remove", "-d",
    )

    /** 危险模式：破坏性根操作、下载即执行、fork bomb、直写块设备。 */
    private val DANGEROUS_PATTERNS: List<Regex> = listOf(
        Regex("""(?i)\brm\s+-[a-zA-Z]*r[a-zA-Z]*\s+((/|\*|/\*|~|/root|/etc|/data|/system)(\s|$)|\$)"""),
        Regex("""(?i)\bchmod\s+(?:-[a-zA-Z]*\s+)?777\s+(/|/\*|~|/root|/etc|/data)(\s|$)"""),
        Regex("""(?i)\b(?:curl|wget|busybox\s+wget)\b[^|\n]*\|\s*(?:sudo\s+)?(?:ba|z|da|a)?sh\b"""),
        Regex("""(?i):\s*\(\s*\)\s*\{\s*:\s*\|\s*:\s*&\s*\}"""),
        Regex("""(?i)>\s*/dev/(?:sd|block|disk|mmcblk|loop)"""),
    )

    /**
     * 空设备与系统解释器路径：命令边界之外的运行环境依赖，允许引用。
     *
     * provider 私有路径（如 Termux 的 bin 目录）**不在此硬编码**，
     * 而是由 provider 通过 `capabilities.allowedRuntimePrefixes` 声明，
     * 调用方按当前终端追加（见 [checkCommand] 的 extraSafePrefixes）。
     */
    private val SAFE_ABSOLUTE_PREFIXES: List<String> = listOf(
        "/dev/null", "/dev/zero", "/dev/urandom", "/dev/random",
        "/system/bin/", "/system/xbin/", "/vendor/bin/", "/product/bin/",
    )

    /** 综合判定：BLOCK 优先于路径越界，路径越界按 BLOCK 处理。 */
    fun checkCommand(
        command: String,
        root: File?,
        extraSafePrefixes: List<String> = emptyList(),
    ): Decision {
        val classified = classify(command)
        if (classified.blocked) return classified
        if (root != null) {
            val escape = findPathEscape(command, root, extraSafePrefixes)
            if (escape != null) return Decision(CommandClass.BLOCK, "path escape: $escape")
        }
        return classified
    }

    /** 命令三层分级（不含路径边界，便于独立单测）。 */
    fun classify(command: String): Decision {
        val raw = command.trim()
        if (raw.isEmpty()) return Decision(CommandClass.AUDIT, "empty")

        DANGEROUS_PATTERNS.firstOrNull { it.containsMatchIn(raw) }?.let {
            return Decision(CommandClass.BLOCK, "dangerous pattern")
        }

        val segments = splitSegments(raw)
        if (segments.isEmpty()) return Decision(CommandClass.AUDIT, "empty")

        for (segment in segments) {
            val head = firstToken(segment)?.let(::basename) ?: continue
            if (head in BLOCK_COMMANDS) return Decision(CommandClass.BLOCK, "blocked command")
        }

        // 含重定向 / 命令替换 / 后台执行 / 写标志 / 管道直译的一律不判 ALLOW。
        if (hasShellSideEffects(raw)) return Decision(CommandClass.AUDIT, "side effects")

        val allReadOnly = segments.all { segment ->
            val tokens = tokenize(segment)
            val head = tokens.firstOrNull()?.let(::basename)
            head != null && head in READ_ONLY_COMMANDS &&
                tokens.none { it in WRITE_FLAGS }
        }
        return if (allReadOnly) Decision(CommandClass.ALLOW) else Decision(CommandClass.AUDIT, "not read-only")
    }

    /** 返回首个越界路径的可读类别（不含敏感全文），无越界返回 null。 */
    fun findPathEscape(
        command: String,
        root: File,
        extraSafePrefixes: List<String> = emptyList(),
    ): String? {
        val base = runCatching { root.canonicalFile }.getOrNull() ?: return null
        for (token in tokenize(command)) {
            val clean = token.trim('\'', '"')
            if (clean.isEmpty() || clean == "." || clean.startsWith("-") || "://" in clean) continue
            if (clean.contains('*') || clean.contains('?') || clean.contains('$') || "=" in clean) continue
            // 显式路径 token，或工作区内已存在的相对条目（含符号链接）都纳入 canonical 越界校验。
            val path = pathToken(token)
            val localChild = runCatching { File(base, clean) }.getOrNull()
            if (path == null && (localChild == null || !localChild.exists())) continue
            val candidate = path ?: clean
            if (isSafeAbsolute(candidate, extraSafePrefixes)) continue
            val target = runCatching {
                val file = File(candidate)
                if (file.isAbsolute) file.canonicalFile else File(base, candidate).canonicalFile
            }.getOrNull() ?: continue
            if (!target.startsWith(base)) {
                return if (candidate.startsWith("/")) "outside workspace" else "relative traversal"
            }
        }
        return null
    }

    /** 仅把明确的文件路径 token 交给边界校验；跳过 URL、选项、环境变量赋值、glob、纯数字。 */
    private fun pathToken(token: String): String? {
        if (token.isEmpty()) return null
        if ("://" in token) return null
        if (token.startsWith("-") || token.startsWith("=")) return null
        if ("=" in token) {
            val left = token.substringBefore('=')
            if (left.isNotEmpty() && left.all { it.isLetterOrDigit() || it == '_' }) return null
        }
        val unquoted = token.trim('\'', '"')
        if (unquoted.isEmpty() || unquoted == ".") return null
        if (unquoted.contains('*') || unquoted.contains('?') || unquoted.contains('$')) return null
        val looksLikePath = unquoted.startsWith("/") || unquoted.startsWith("./") ||
            unquoted.startsWith("../") || unquoted.contains('/')
        return if (looksLikePath) unquoted else null
    }

    private fun isSafeAbsolute(path: String, extraSafePrefixes: List<String> = emptyList()): Boolean =
        path.startsWith("/") &&
            (SAFE_ABSOLUTE_PREFIXES + extraSafePrefixes).any { path == it || path.startsWith(it) }

    private fun hasShellSideEffects(raw: String): Boolean {
        if (raw.any { it == '>' || it == '<' || it == '`' || it == '\n' || it == '\r' }) return true
        // 后台执行 `&`（排除逻辑与 `&&`）
        if (Regex("""(?<!&) &(?!&)""").containsMatchIn(raw)) return true
        if ("$(" in raw) return true
        val segments = splitSegments(raw)
        // 管道右侧是解释器（curl | sh 等）已在 DANGEROUS_PATTERNS 覆盖；
        // 其余管道若全部为只读段，仍可能安全，这里保守地要求管道也无非只读命令。
        return segments.any { segment ->
            val tokens = tokenize(segment)
            tokens.firstOrNull()?.let(::basename) !in READ_ONLY_COMMANDS ||
                tokens.any { it in WRITE_FLAGS }
        }
    }

    /** 按 shell 元字符拆分命令段，忽略单/双引号内的元字符。 */
    private fun splitSegments(command: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var escaped = false
        var i = 0
        while (i < command.length) {
            val c = command[i]
            if (escaped) {
                current.append(c)
                escaped = false
                i++
                continue
            }
            when {
                c == '\\' && quote != '\'' -> { escaped = true; current.append(c) }
                quote != null -> {
                    current.append(c)
                    if (c == quote) quote = null
                }
                c == '\'' || c == '"' -> { quote = c; current.append(c) }
                c == ';' || c == '|' || c == '&' || c == '\n' || c == '\r' -> {
                    val part = current.toString().trim()
                    if (part.isNotEmpty()) out.add(part)
                    current.clear()
                }
                else -> current.append(c)
            }
            i++
        }
        val tail = current.toString().trim()
        if (tail.isNotEmpty()) out.add(tail)
        return out
    }

    private fun tokenize(segment: String): List<String> =
        segment.split(Regex("""\s+""")).filter { it.isNotEmpty() }

    private fun firstToken(segment: String): String? = tokenize(segment).firstOrNull()

    private fun basename(token: String): String =
        token.trim('\'', '"').substringAfterLast('/').lowercase()
}
