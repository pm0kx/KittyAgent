package com.kitty.agent.agent.skill

/**
 * 技能 `allowed-tools` 声明的工具名 → 本 Agent 注册的工具名（snake_case）映射。
 *
 * 技能多由桌面 Claude Code 编写，frontmatter 里写的是 PascalCase 名（Read/Grep/Bash…），
 * 而本 Agent 注册的是 snake_case（read_file/grep/run_shell…）。不做映射会把合法限制误判为
 * 「未知工具」，导致白名单失效或误杀。
 *
 * 对齐原则（来自实施文档 A2）：
 * - 映射表以真实注册名为准（见 ToolCatalog / AgentRunner）。
 * - `Bash(git:*)` 这类带参数的写法取主名 `run_shell`。
 * - 映射表外的名字（自定义/MCP/未知）原样返回，调用点据此「默认放行」，降低误杀。
 */
object SkillToolAliases {
    /** PascalCase（桌面规范） → 本 Agent 真实注册名。 */
    private val ALIAS = mapOf(
        "Read" to "read_file",
        "Write" to "write_file",
        "Edit" to "edit_file",
        "Glob" to "glob",
        "Grep" to "grep",
        "Bash" to "run_shell",
        "WebFetch" to "web_fetch",
        "WebSearch" to "web_search",
        "ListDir" to "list_dir",
        "Delete" to "delete_file",
        "PowerShell" to "run_shell",
        "Task" to "task",
    )

    /**
     * 规范化单个工具名：
     * 1. 去掉括号参数（如 `Bash(git:*)` → `Bash`）；
     * 2. 命中别名表则转真实名；
     * 3. 已是 snake_case 或未知名原样返回（调用点默认放行）。
     */
    fun normalize(raw: String): String {
        val name = raw.trim()
        if (name.isEmpty()) return name
        val base = name.substringBefore('(').trim()
        return ALIAS[base] ?: base
    }

    /** 规范化一批工具名（去重、保序），供白名单写入使用。 */
    fun normalizeAll(raw: Collection<String>): Set<String> =
        raw.map { normalize(it) }.filter { it.isNotEmpty() }.toSet()
}
