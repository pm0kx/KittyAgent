package com.kitty.agent.agent.skill

import com.kitty.agent.agent.AgentTrace
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream

/**
 * L2 · SkillManager：扫描 skills 根目录、校验、生成常驻清单、按需加载正文。
 *
 * 渐进披露：system prompt 只注入 name + description（[systemPromptFragment]），
 * 模型判断命中后再调用 use_skill 工具取正文（[loadBody]），正文不占常驻上下文。
 *
 * 同时提供管理 API（list/create/delete/invalid），供设置页「技能管理」使用。
 */
class SkillManager(private val skillsRoot: File) {

    /** 单个 skill 的展示信息（供设置页列表与编辑弹窗预填）。 */
    data class SkillInfo(
        val name: String,
        val description: String,
        val dir: File,
        val allowedTools: String = "",
    )

    /** 解析失败的目录：目录名 + 原因，供设置页提示用户修正 SKILL.md。 */
    data class InvalidSkill(val dirName: String, val reason: String)

    private fun skillDirs(): Array<File> =
        skillsRoot.listFiles { dir ->
            // 排除 .staging_ / .import_ / .edit_ 等临时目录，避免 reload 时把半成品误扫为技能。
            dir.isDirectory && !dir.name.startsWith(".") && File(dir, "SKILL.md").isFile
        } ?: emptyArray()

    /** key = skill name；解析失败的目录被跳过，不拖垮整个 skill 体系。 */
    private var registry: Map<String, SkillMeta> = scanRegistry()

    private fun scanRegistry(): Map<String, SkillMeta> = skillDirs()
        .mapNotNull { dir -> runCatching { SkillParser.parse(dir) }.getOrNull() }
        .associateBy { it.name }

    /**
     * 重新扫描 skills 目录并刷新注册表。
     * 供长生命周期实例（AppContainer / AgentRunner）在 create_skill 落盘后调用，
     * 使新建技能对 use_skill、system prompt 清单、/ 快捷引用立即可见。
     */
    fun reload() {
        registry = scanRegistry()
    }

    /** 扫描时发现的解析错误（供设置页展示，便于用户修正 SKILL.md）。 */
    val parseErrors: List<String> get() = invalidSkills().map { "${it.dirName}: ${it.reason}" }

    fun invalidSkills(): List<InvalidSkill> = skillDirs().mapNotNull { dir ->
        runCatching { SkillParser.parse(dir) }.exceptionOrNull()?.let {
            InvalidSkill(dir.name, it.message ?: it.javaClass.simpleName)
        }
    }

    /** 管理用：列出全部合法 skill 的名称与描述（按名称排序）。 */
    fun list(): List<SkillInfo> = registry.values
        .sortedBy { it.name }
        .map { SkillInfo(it.name, it.description, it.dir, it.allowedTools) }

    /**
     * 常驻 system prompt 的清单片段（只有 name + description）。
     * [enabledNames] 为空集合表示「全部启用」；非空时仅注入名单内的 skill。
     */
    fun systemPromptFragment(enabledNames: Set<String> = emptySet()): String = buildString {
        val visible = registry.values.filter { enabledNames.isEmpty() || it.name in enabledNames }
        if (visible.isEmpty()) return@buildString
        append("<available_skills>\n")
        visible.forEach { s ->
            append("<skill>\n<name>${s.name}</name>\n")
            append("<description>${s.description}</description>\n</skill>\n")
        }
        append("</available_skills>\n")
        append("When a request matches a skill, call the use_skill tool to load its full instructions before proceeding.\n")
    }

    /** use_skill 命中时返回正文（渐进披露的“展开”一步）。 */
    fun loadBody(name: String): String {
        val skill = registry[name]
            ?: return "Skill '$name' not found. Available: ${registry.keys.sorted().joinToString()}"
        return "## Skill: ${skill.name}\n\n${skill.body}"
    }

    /** 读取 skill 纯正文（不含标题包装），供设置页详情页展示 SKILL.md body。 */
    fun readBody(name: String): String = registry[name]?.body.orEmpty()

    /**
     * A3：按技能名取规范化后的 allowed-tools 工具名集合。
     * 复用 [SkillMeta.allowedTools]（frontmatter 已解析），经别名表映射到真实注册名。
     * 空集合表示该技能未声明限制（调用方据此「不约束」）。
     */
    fun allowedToolsFor(name: String): Set<String> {
        val raw = registry[name]?.allowedTools ?: return emptySet()
        if (raw.isBlank()) return emptySet()
        return SkillToolAliases.normalizeAll(raw.split(Regex("[,\\s]+")))
    }

    /**
     * B2：把 skill 内的相对路径安全解析为绝对路径，防目录越界。
     * readReference 与 run_skill_script 共用这一道越界检查，避免两处各写一份导致漏洞。
     * 返回 null 表示技能不存在、路径越界或文件不存在。
     */
    fun resolveSkillFile(name: String, relativePath: String): File? {
        val skill = registry[name] ?: return null
        val root = skill.dir.canonicalFile.toPath()
        val target = File(skill.dir, relativePath).canonicalFile.toPath()
        if (!target.startsWith(root)) return null
        val file = target.toFile()
        return if (file.isFile) file else null
    }

    /** 安全读取 skill 内的 references/ 相对文件，防目录越界。 */
    fun readReference(name: String, relativePath: String): String? =
        resolveSkillFile(name, relativePath)?.readText()

    /**
     * 设置页「技能文件」只读浏览：列出技能目录内的全部文件与目录（相对路径）。
     * 与 [skillDirs] 一致地跳过隐藏项与临时目录；符号链接指向目录外时直接忽略。
     * [SkillFileEntry.relativePath] 目录以 "/" 结尾，可直接传给 [readSkillFile]。
     */
    data class SkillFileEntry(
        val relativePath: String,
        val name: String,
        val size: Long,
        val isDirectory: Boolean,
        val depth: Int,
    )

    /** 只读打开技能内单个文件的结果：文本可直接展示，二进制/超大模型走分享。 */
    sealed interface SkillFileContent {
        data class Text(val text: String, val size: Long) : SkillFileContent
        data class Binary(val size: Long) : SkillFileContent
        data class TooLarge(val size: Long) : SkillFileContent
        data object NotFound : SkillFileContent
    }

    fun listSkillFiles(name: String): List<SkillFileEntry> {
        val skill = registry[name] ?: return emptyList()
        val root = skill.dir.canonicalFile.toPath()
        val out = ArrayList<SkillFileEntry>()

        fun walk(dir: File, prefix: String, depth: Int) {
            if (depth > MAX_SKILL_FILE_DEPTH || out.size >= MAX_SKILL_FILE_ENTRIES) return
            val children = dir.listFiles() ?: return
            // SKILL.md 置顶，其次目录，最后按名称字典序。
            val sorted = children.sortedWith(
                compareBy<File> { !it.name.equals("SKILL.md", ignoreCase = true) }
                    .thenBy { !it.isDirectory }
                    .thenBy { it.name.lowercase() },
            )
            for (child in sorted) {
                if (out.size >= MAX_SKILL_FILE_ENTRIES) return
                if (child.name.startsWith(".")) continue
                val canonical = runCatching { child.canonicalFile.toPath() }.getOrNull() ?: continue
                if (!canonical.startsWith(root)) continue
                val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                val isDir = child.isDirectory
                out += SkillFileEntry(
                    relativePath = if (isDir) "$rel/" else rel,
                    name = child.name,
                    size = if (isDir) 0L else child.length(),
                    isDirectory = isDir,
                    depth = depth,
                )
                if (isDir) walk(child, rel, depth + 1)
            }
        }
        walk(skill.dir, "", 0)
        return out
    }

    /**
     * 只读读取技能内文件，复用 [resolveSkillFile] 的越界校验。
     * 超过 [maxBytes] 返回 [SkillFileContent.TooLarge]，二进制（含 NUL 字节或非文本扩展名）
     * 返回 [SkillFileContent.Binary]，绝不按 UTF-8 强行解码，避免乱码与内存放大。
     */
    fun readSkillFile(
        name: String,
        relativePath: String,
        maxBytes: Int = MAX_PREVIEW_BYTES,
    ): SkillFileContent {
        val file = resolveSkillFile(name, relativePath) ?: return SkillFileContent.NotFound
        val size = file.length()
        if (size > maxBytes) return SkillFileContent.TooLarge(size)
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return SkillFileContent.NotFound
        if (bytes.size > maxBytes) return SkillFileContent.TooLarge(bytes.size.toLong())
        if (!isTextSkillFile(file.name) || hasBinaryMarker(bytes)) {
            return SkillFileContent.Binary(bytes.size.toLong())
        }
        return SkillFileContent.Text(String(bytes, Charsets.UTF_8), bytes.size.toLong())
    }

    private fun isTextSkillFile(name: String): Boolean {
        val lower = name.lowercase()
        if (lower in TEXT_FILE_NAMES) return true
        val dot = lower.lastIndexOf('.')
        if (dot <= 0 || dot == lower.lastIndex) return false
        return lower.substring(dot + 1) in TEXT_FILE_EXTENSIONS
    }

    private fun hasBinaryMarker(bytes: ByteArray): Boolean {
        val limit = minOf(bytes.size, 8192)
        for (i in 0 until limit) if (bytes[i] == 0.toByte()) return true
        return false
    }

    /**
     * 创建一个 skill：把 SKILL.md 正文写入 <skillsRoot>/<name>/SKILL.md。
     * name 取 frontmatter 的 name（由 [SkillParser.parse] 校验），目录名随之命名。
     * 校验失败或 name 非法时回滚，不留下坏目录。
     */
    fun createSkill(content: String): Result<SkillMeta> = runCatching {
        skillsRoot.mkdirs()
        // 先解析正文拿到合法 name（parse 需要目录，故用临时目录校验）。
        val staging = File(skillsRoot, ".staging_" + System.currentTimeMillis())
        if (!staging.mkdirs()) throw SkillParseException("无法创建临时目录")
        try {
            File(staging, "SKILL.md").writeText(content)
            val meta = SkillParser.parse(staging) // 完整规范校验
            val target = File(skillsRoot, meta.name)
            if (target.exists()) throw SkillParseException("技能已存在: ${meta.name}")
            if (!staging.renameTo(target)) {
                // 跨设备 rename 可能失败，退化为复制。
                target.mkdirs()
                File(target, "SKILL.md").writeText(content)
                staging.deleteRecursively()
            }
            reload() // 落盘后立即刷新注册表，使本次会话内 use_skill / 清单可见新技能。
            AgentTrace.info("SkillCreate", "技能创建成功 name=${meta.name} dir=${target.name}")
            meta.copy(dir = target)
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    /**
     * 安装内置技能：仅当同名技能不存在时写入，不覆盖用户已有/同名技能。
     * 返回 true 表示本次确实新装了一个内置技能。
     */
    fun installBuiltin(name: String, content: String): Boolean {
        if (availableNames().contains(name)) {
            AgentTrace.info("SkillBuiltin", "内置技能已存在，跳过 name=$name")
            return false
        }
        val installed = installSkill(mapOf("SKILL.md" to content.toByteArray(Charsets.UTF_8)))
        reload()
        AgentTrace.info("SkillBuiltin", "内置技能安装完成 name=${installed.name}")
        return true
    }

    /**
     * 编辑一个已安装技能的元数据：只改 name / description / allowed-tools，正文 body 原样保留。
     * name 变化时同步重命名目录；若目标名已被其它技能占用则拒绝。
     * 返回新的 SkillMeta；调用方需自行刷新 enabledSkills 白名单（旧名 → 新名）。
     */
    fun updateSkillMeta(
        dirName: String,
        newName: String,
        newDescription: String,
        newAllowedTools: String,
    ): Result<SkillMeta> = runCatching {
        val root = skillsRoot.canonicalFile.toPath()
        val source = File(skillsRoot, dirName).canonicalFile
        if (!source.toPath().startsWith(root) || source == skillsRoot.canonicalFile) {
            throw SkillParseException("非法技能目录")
        }
        val skillFile = File(source, "SKILL.md")
        if (!skillFile.isFile) throw SkillParseException("缺少 SKILL.md")

        // 先在临时目录用真实解析器校验重写结果，避免写坏已有技能。
        val staging = File(skillsRoot, ".edit_" + System.nanoTime())
        if (!staging.mkdirs()) throw SkillParseException("无法创建临时目录")
        try {
            val rewritten = SkillParser.rewriteMeta(skillFile.readText(), newName, newDescription, newAllowedTools)
            File(staging, "SKILL.md").writeText(rewritten)
            val meta = SkillParser.parse(staging) // 完整校验新 name/desc

            if (meta.name == dirName) {
                // 名称不变：就地写回。
                skillFile.writeText(rewritten)
                reload()
                AgentTrace.info("SkillEdit", "技能元数据更新 name=${meta.name} allowedTools=${meta.allowedTools}")
                meta.copy(dir = source)
            } else {
                // 名称变化：先把新内容写回源目录（rewrite 只写进了 staging 用于校验），
                // 再重命名目录（连同 references 等附属文件一起迁移）。
                skillFile.writeText(rewritten)
                val target = File(skillsRoot, meta.name).canonicalFile
                if (!target.toPath().startsWith(root)) throw SkillParseException("非法目标名称")
                if (target.exists()) throw SkillParseException("目标技能名已存在: ${meta.name}")
                if (!source.renameTo(target)) throw SkillParseException("无法重命名技能目录")
                reload()
                AgentTrace.info(
                    "SkillEdit",
                    "技能重命名 $dirName -> ${meta.name} allowedTools=${meta.allowedTools}",
                )
                meta.copy(dir = target)
            }
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    /** 删除一个 skill（按目录名，防越界）。 */
    fun deleteSkill(dirName: String): Boolean {
        val target = File(skillsRoot, dirName).canonicalFile
        val root = skillsRoot.canonicalFile
        if (!target.toPath().startsWith(root.toPath())) return false
        if (target == root) return false
        return target.deleteRecursively()
    }

    // ---- 导入（L2 ·  skill.md / .skill / .zip）----

    /** 导入结果：成功导入的技能名，以及其中覆盖更新（原本已存在）的技能名。 */
    data class SkillImportResult(
        val imported: List<String>,
        val replaced: List<String>,
        /** F4：本次是否为单文件纯文本导入（未携带同级资源），供 UI 提示用户改用 zip/文件夹。 */
        val singleFileText: Boolean = false,
    )

    /** 一次安装的结果：技能名 + 是否覆盖了同名技能。 */
    private data class InstalledSkill(val name: String, val existed: Boolean)

    /**
     * 从文件内容导入技能。按扩展名或魔数自动区分 zip 包与单文件：
     *  - .zip（或 PK 魔数）：可含多个技能目录，每个含 SKILL.md 的目录导入为一个技能，并保留 references 等附属文件。
     *  - .md / .skill / 其它文本：按单个 SKILL.md 正文导入。
     * 同名技能会被覆盖更新（重导入即升级）。
     */
    fun importFromFile(fileName: String, bytes: ByteArray): Result<SkillImportResult> = runCatching {
        val result = if (fileName.endsWith(".zip", ignoreCase = true) || isZipMagic(bytes)) {
            importZip(bytes)
        } else {
            val content = bytes.toString(Charsets.UTF_8)
            val installed = installSkill(mapOf("SKILL.md" to content.toByteArray(Charsets.UTF_8)))
            SkillImportResult(
                imported = listOf(installed.name),
                replaced = if (installed.existed) listOf(installed.name) else emptyList(),
                singleFileText = true,
            )
        }
        reload() // 导入落盘后立即刷新注册表。
        AgentTrace.info(
            "SkillImport",
            "导入落盘完成 source=$fileName bytes=${bytes.size} 新增=${result.imported} 覆盖=${result.replaced}",
        )
        result
    }.onFailure { e ->
        AgentTrace.warn("SkillImport", "导入失败 source=$fileName：${e.message}", e)
    }

    /** 单独导入一份 SKILL.md 文本。 */
    fun importSkillText(content: String): Result<SkillMeta> = runCatching {
        val installed = installSkill(mapOf("SKILL.md" to content.toByteArray(Charsets.UTF_8)))
        SkillParser.parse(File(skillsRoot, installed.name))
    }

    /**
     * 原子安装一个技能目录：先写临时目录并用真实 SKILL.md 完整校验，最后覆盖同名目录。
     * files 的 key 必须是技能内的相对路径（如 SKILL.md、references/a.md）。
     * 返回技能名与是否覆盖了原有技能。
     */
    private fun installSkill(files: Map<String, ByteArray>): InstalledSkill {
        skillsRoot.mkdirs()
        val rootPath = skillsRoot.canonicalFile.toPath()
        val staging = File(skillsRoot, ".import_" + System.nanoTime())
        if (!staging.mkdirs()) throw SkillParseException("无法创建临时导入目录")
        try {
            files.forEach { (rel, data) ->
                val safe = normalizeRelative(rel)
                    ?: throw SkillParseException("非法文件路径: $rel")
                val target = File(staging, safe).canonicalFile
                if (!target.toPath().startsWith(staging.canonicalFile.toPath())) {
                    throw SkillParseException("路径越界: $rel")
                }
                target.parentFile?.mkdirs()
                target.writeBytes(data)
            }
            val meta = SkillParser.parse(staging)
            val targetDir = File(skillsRoot, meta.name).canonicalFile
            if (!targetDir.toPath().startsWith(rootPath)) throw SkillParseException("非法技能名")
            val existed = targetDir.exists()
            if (existed && !targetDir.deleteRecursively()) throw SkillParseException("无法覆盖同名技能: ${meta.name}")
            if (!staging.renameTo(targetDir)) {
                targetDir.mkdirs()
                files.forEach { (rel, data) ->
                    val safe = normalizeRelative(rel) ?: return@forEach
                    File(targetDir, safe).apply { parentFile?.mkdirs() }.writeBytes(data)
                }
                staging.deleteRecursively()
            }
            return InstalledSkill(meta.name, existed)
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    private fun importZip(bytes: ByteArray): SkillImportResult {
        val files = LinkedHashMap<String, ByteArray>()
        var totalBytes = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val path = normalizeZipEntryPath(entry.name)
                    if (path != null && files.size < MAX_ZIP_ENTRIES) {
                        val data = zip.readBytes()
                        totalBytes += data.size
                        if (totalBytes <= MAX_ZIP_TOTAL_BYTES && data.size <= MAX_ZIP_ENTRY_BYTES) {
                            files[path] = data
                        }
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return installFromFiles(files, "压缩包")
    }

    /**
     * F3：从「相对路径 → 字节」映射安装技能，供文件夹导入复用。
     * 按每份 SKILL.md 分组（支持选中目录内含多个技能），复用 installSkill 的越界校验与同名覆盖。
     * [sourceLabel] 仅用于错误信息（压缩包 / 文件夹）。
     */
    fun importFiles(files: Map<String, ByteArray>): SkillImportResult =
        installFromFiles(files, "文件夹").also { reload() }

    /** 把文件映射按 SKILL.md 分组后逐个安装；importZip 与 importFiles 共用。 */
    private fun installFromFiles(files: Map<String, ByteArray>, sourceLabel: String): SkillImportResult {
        val skillMdPaths = files.keys
            .filter { it.substringAfterLast('/').equals("SKILL.md", ignoreCase = true) }
            .sorted()
        if (skillMdPaths.isEmpty()) throw SkillParseException("$sourceLabel 中未找到 SKILL.md")
        val bases = skillMdPaths.map { it.substringBeforeLast('/', "") }

        val imported = mutableListOf<String>()
        val replaced = mutableListOf<String>()
        for (base in bases) {
            val skillFiles = LinkedHashMap<String, ByteArray>()
            for ((path, data) in files) {
                if (isInsideNestedSkill(path, base, bases)) continue
                val rel = relativeToSkillBase(path, base) ?: continue
                val target = if (rel.equals("SKILL.md", ignoreCase = true)) "SKILL.md" else rel
                skillFiles[target] = data
            }
            val skillMdBytes = skillFiles["SKILL.md"] ?: continue
            if (skillMdBytes.isEmpty()) continue
            val installed = installSkill(skillFiles)
            if (installed.existed) replaced += installed.name
            imported += installed.name
        }
        if (imported.isEmpty()) throw SkillParseException("$sourceLabel 中没有可导入的技能")
        return SkillImportResult(imported.distinct(), replaced.distinct())
    }

    /** 把 zip 内的路径规范为技能内的相对路径；拒绝绝对路径与 .. 越界。 */
    private fun normalizeZipEntryPath(raw: String): String? {
        val parts = raw.replace('\\', '/').trimStart('/').split('/')
            .filter { it.isNotBlank() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        return parts.joinToString("/")
    }

    private fun normalizeRelative(raw: String): String? = normalizeZipEntryPath(raw)

    private fun relativeToSkillBase(path: String, base: String): String? {
        if (base.isBlank()) return path
        val prefix = "$base/"
        if (!path.startsWith(prefix)) return null
        return path.removePrefix(prefix).takeIf { it.isNotBlank() }
    }

    /** 跳过隶属于更深一层技能的文件，避免父技能把子技能文件一起吸收。 */
    private fun isInsideNestedSkill(path: String, base: String, bases: List<String>): Boolean =
        bases.any { other ->
            other != base && isPathInsideBase(path, other) &&
                (base.isBlank() || isPathInsideBase(other, base))
        }

    private fun isPathInsideBase(path: String, base: String): Boolean =
        base.isBlank() || path == base || path.startsWith("$base/")

    private fun isZipMagic(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        return b0 == 0x50 && b1 == 0x4B &&
            ((b2 == 0x03 && b3 == 0x04) ||
                (b2 == 0x05 && b3 == 0x06) ||
                (b2 == 0x07 && b3 == 0x08))
    }

    companion object {
        private const val MAX_ZIP_ENTRIES = 500
        private const val MAX_ZIP_ENTRY_BYTES = 4 * 1024 * 1024
        private const val MAX_ZIP_TOTAL_BYTES = 32 * 1024 * 1024
        private const val MAX_SKILL_FILE_ENTRIES = 500
        private const val MAX_SKILL_FILE_DEPTH = 8

        /** 技能文件只读预览上限：1 MB，与工作区文件编辑器一致。 */
        const val MAX_PREVIEW_BYTES = 1_048_576

        private val TEXT_FILE_NAMES = setOf(
            "makefile", "dockerfile", "license", "licence", "readme", "changelog",
            "notice", "contributing", "authors", "codeowners", "security", "procfile",
            "gemfile", "rakefile", "podfile", "vagrantfile",
        )

        private val TEXT_FILE_EXTENSIONS = setOf(
            "txt", "text", "md", "markdown", "mdx", "rst", "adoc", "tex", "bib",
            "json", "jsonc", "json5", "yaml", "yml", "toml", "ini", "cfg", "conf",
            "properties", "env", "xml", "xsd", "xsl", "xslt", "csv", "tsv", "log",
            "lock", "mod", "sum", "plist", "ipynb",
            "html", "htm", "css", "scss", "sass", "less", "js", "mjs", "cjs", "jsx",
            "ts", "tsx", "vue", "svelte", "astro", "graphql", "gql", "svg",
            "kt", "kts", "java", "groovy", "gradle", "scala", "sc", "clj", "cljs",
            "py", "pyw", "rb", "php", "go", "rs", "c", "h", "cc", "cpp", "cxx",
            "hpp", "hh", "cs", "swift", "m", "mm", "dart", "lua", "r", "pl", "pm",
            "ex", "exs", "erl", "hrl", "sh", "bash", "zsh", "fish", "bat", "cmd",
            "ps1", "psm1", "sql", "diff", "patch", "proto", "mk", "cmake", "ninja",
            "gitignore", "gitattributes", "editorconfig", "npmrc", "yarnrc",
            "prettierrc", "eslintrc", "babelrc", "dockerignore",
        )
    }

    fun availableNames(): Set<String> = registry.keys
    fun isEmpty(): Boolean = registry.isEmpty()
}
