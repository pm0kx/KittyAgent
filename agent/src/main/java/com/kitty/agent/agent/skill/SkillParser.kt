package com.kitty.agent.agent.skill

import java.io.File

/**
 * L2 · SKILL.md 解析与校验（按 Claude Agent Skills 开放规范自写，未拷贝任何 AGPL 源码）。
 *
 * 校验规则（与主流实现一致的开放规范）：
 *   - name       : 必填、非空、去首尾空白后一致、长度 <= 64、不以 '.' 开头、不含 / \ 或控制字符
 *   - description: 必填、非空、<= 1024 字符（超出截断）
 *   - 目录名 = name，故 name 必须是合法目录名
 *   - 正文为 Markdown，可含相对路径引用（如 references/xxx.md），加载时做路径越界检查
 */
data class SkillMeta(
    val name: String,
    val description: String,
    val body: String,
    val dir: File,
    /** allowed-tools 原始字符串（空格/逗号分隔的工具名），空表示未设置。 */
    val allowedTools: String = "",
    /** 完整 frontmatter（保留未知字段，供编辑写回时不丢失其它元数据）。 */
    val frontmatter: Map<String, String> = emptyMap(),
)

class SkillParseException(message: String) : Exception(message)

object SkillParser {
    private const val MAX_NAME = 64
    private const val MAX_DESC = 1024

    /** 解析一个 skill 目录下的 SKILL.md，做完整规范校验。 */
    fun parse(skillDir: File): SkillMeta {
        val file = File(skillDir, "SKILL.md")
        if (!file.isFile) throw SkillParseException("缺少 SKILL.md: ${file.path}")
        val (frontmatter, body) = splitFrontmatter(file.readText())
        val name = validateName(frontmatter["name"])
        val description = validateDescription(frontmatter["description"])
        val allowedTools = normalizeAllowedTools(frontmatter["allowed-tools"])
        return SkillMeta(name, description, body.trim(), skillDir, allowedTools, frontmatter)
    }

    /**
     * 按 Anthropic Agent Skills 规范解析 allowed-tools：
     * 支持空格/逗号分隔的字符串，也支持 YAML 列表（每行 "- xxx"）。统一规范化为空格分隔。
     * 空值返回空字符串。
     */
    private fun normalizeAllowedTools(raw: String?): String {
        if (raw == null) return ""
        val cleaned = raw.trim().trim('"').trim('\'')
        if (cleaned.isEmpty()) return ""
        // YAML 列表：形如 "- Read\n- Grep" 或 "[Read, Grep]"；拆出每行的 "- " 项。
        val parts = cleaned.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { line ->
                val withoutDash = line.removePrefix("-").trim()
                withoutDash.removePrefix("[").removeSuffix("]").trim()
            }
            .flatMap { it.split(Regex("[,\\s]+")) }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return parts.distinct().joinToString(" ")
    }

    /** 只取 name + description 生成常驻清单，不读正文——渐进披露的关键。 */
    fun parseMetaOnly(skillDir: File): Pair<String, String> {
        val file = File(skillDir, "SKILL.md")
        if (!file.isFile) throw SkillParseException("缺少 SKILL.md: ${file.path}")
        val (fm, _) = splitFrontmatter(file.readText())
        return validateName(fm["name"]) to validateDescription(fm["description"])
    }

    private fun splitFrontmatter(raw: String): Pair<Map<String, String>, String> {
        val text = raw.trimStart().removePrefix("\uFEFF")
        if (!text.startsWith("---")) throw SkillParseException("缺少 frontmatter 起始 ---")
        val end = text.indexOf("\n---", 3).takeIf { it > 0 }
            ?: throw SkillParseException("缺少 frontmatter 结束 ---")
        val fmBlock = text.substring(3, end)
        val body = text.substring(end + 4)
        val map = fmBlock.lineSequence()
            .mapNotNull { line ->
                val i = line.indexOf(':')
                if (i <= 0) null else line.substring(0, i).trim() to
                    line.substring(i + 1).trim().trim('"').trim('\'')
            }
            .toMap()
        return map to body
    }

    private fun validateName(v: String?): String {
        val name = v?.trim() ?: throw SkillParseException("name 必填")
        require(name.isNotEmpty()) { "name 不能为空" }
        require(name.length <= MAX_NAME) { "name 超过 $MAX_NAME 字符" }
        require(!name.startsWith(".")) { "name 不能以 . 开头" }
        require(name.none { it == '/' || it == '\\' || it.isISOControl() }) {
            "name 不能含 / \\ 或控制字符"
        }
        return name
    }

    private fun validateDescription(v: String?): String {
        val desc = v?.trim().takeUnless { it.isNullOrEmpty() }
            ?: throw SkillParseException("description 必填")
        return if (desc.length > MAX_DESC) desc.take(MAX_DESC) else desc
    }

    /**
     * 重写 SKILL.md 的 frontmatter：只改 name / description / allowed-tools 三个字段，
     * 其余 frontmatter 字段与正文 body 原样保留。用于「已安装技能元数据编辑」。
     * 返回重写后的完整文本，未落盘；由调用方决定写入并 reload。
     */
    fun rewriteMeta(
        original: String,
        newName: String,
        newDescription: String,
        newAllowedTools: String,
    ): String {
        val (frontmatter, body) = splitFrontmatter(original)
        val validatedName = validateName(newName)
        val validatedDesc = validateDescription(newDescription)
        val tools = normalizeAllowedTools(newAllowedTools)

        // 保留原有字段顺序；覆盖三个受支持字段，其余原样写回。
        val updated = LinkedHashMap<String, String>(frontmatter)
        updated["name"] = validatedName
        updated["description"] = validatedDesc
        if (tools.isEmpty()) updated.remove("allowed-tools") else updated["allowed-tools"] = tools

        return buildString {
            append("---\n")
            updated.forEach { (k, v) ->
                append(k).append(": ").append(escapeScalar(v)).append('\n')
            }
            append("---\n")
            append(body)
        }
    }

    /** 若标量含需转义的冒号/井号/前后引号，则加双引号，保证 YAML 往返安全。 */
    private fun escapeScalar(v: String): String {
        val needsQuote = v.contains(':') || v.contains('#') || v.contains('\n') ||
            v.startsWith(" ") || v.endsWith(" ")
        if (!needsQuote) return v
        return "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
    }
}
