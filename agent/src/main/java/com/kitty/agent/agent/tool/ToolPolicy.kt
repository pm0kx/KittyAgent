package com.kitty.agent.agent.tool

import com.kitty.agent.agent.AgentMode
import com.kitty.agent.agent.AgentSettings
import com.kitty.agent.agent.PermissionMode

/**
 * 运行期的工具能力边界。
 *
 * 规划阶段用它裁剪注册表，执行阶段用它做二次兜底，确保 Plan / 只读模式
 * 不是只靠系统提示词约束，而是即使模型强行请求写操作也会被拒绝。
 */
object ToolPolicy {

    /**
     * 系统必需工具：始终注册，不受 disabledTools 影响。
     * - job_list / job_output：后台任务体系依赖，关闭后无法读取后台输出。
     * - use_skill / read_skill_reference / create_skill：Skill 渐进披露与创建链路的核心。
     * - save_memory：长期记忆显式写入通道，锁定常开（自动沉淀总开关关闭时仍不注册）。
     * - ask_user：执行中与用户确认的关键通道，锁定常开（无 UI 环境时工具自身报不可用）。
     */
    val LOCKED_TOOL_NAMES: Set<String> = setOf(
        "job_list", "job_output", "use_skill", "read_skill_reference", "create_skill", "save_memory",
        "ask_user",
    )

    fun isLocked(name: String): Boolean = name in LOCKED_TOOL_NAMES

    /**
     * A7：技能 `allowed-tools` 白名单的豁免判定。
     * 这批工具即使不在技能白名单里也恒定可用，避免技能一激活就自我锁死
     * （use_skill 无法再加载、read_skill_reference 读不到自身资源等）。
     *
     * 直接复用 [LOCKED_TOOL_NAMES]（取值同源，禁止另建第二份常量），
     * 只在这里用函数名表达「技能白名单不约束」这一独立语义。
     */
    fun isSkillExempt(name: String): Boolean = name in LOCKED_TOOL_NAMES

    /** 返回拒绝原因；`null` 表示当前模式允许调用该工具。 */
    fun blockedReason(tool: AgentTool, settings: AgentSettings): String? {
        if (!tool.mutating) return null
        return when {
            settings.agentMode == AgentMode.PLAN -> settings.strings.planBlocked(tool.name)
            settings.permissionMode == PermissionMode.READ_ONLY -> settings.strings.readOnlyBlocked(tool.name)
            else -> null
        }
    }

    fun allows(tool: AgentTool, settings: AgentSettings): Boolean =
        blockedReason(tool, settings) == null
}
