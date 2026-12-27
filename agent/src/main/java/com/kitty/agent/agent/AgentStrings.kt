package com.kitty.agent.agent

/**
 * 运行期用户可见文案。界面层可注入本地化实现；默认使用中文，
 * 便于测试与在非 Android 环境复用 agent 模块。
 */
interface AgentStrings {
    fun unknownTool(name: String): String
    fun noUserMessage(): String
    fun modelRequestFailed(message: String): String
    fun modelEmptyResponse(): String
    fun responseInterrupted(message: String): String
    fun invalidToolArguments(raw: String): String
    fun maxRoundsReached(max: Int): String
    /** 达到轮次上限且仍有未完成待办时的停止提示。 */
    fun maxRoundsWithPendingTodos(max: Int, pending: Int): String
    /** 注入给模型的续跑指令：任务未完成，不得收尾。 */
    fun continuationNudge(remaining: Int, items: String): String
    /** 临近轮次上限且有未完成待办时的一次性收尾引导，防止模型陷入无限验证。 */
    fun finalizationNudge(remaining: Int, items: String): String
    /** 开工引导：首轮已有工具动作但清单为空，提醒先建立任务清单。 */
    fun todoKickoffNudge(): String
    fun approvalDenied(name: String): String
    fun toolTimeout(name: String): String
    fun toolFailed(message: String?): String
    fun planBlocked(name: String): String
    fun readOnlyBlocked(name: String): String
    fun mcpCallFailed(message: String?): String
    fun mcpCallFailedSummary(): String
    fun mcpNotReady(): String
    /** A6：技能 allowed-tools 白名单拦截时的提示。 */
    fun skillToolBlocked(name: String, allowed: String): String
    /** B7：run_skill_script 相关提示。 */
    fun skillScriptNotFound(name: String, path: String): String
    fun skillScriptUnsupported(ext: String): String
    fun skillScriptInterpreterMissing(interpreter: String): String
    fun skillScriptHeader(interpreter: String, exit: Int, durationMs: Long): String
    fun skillScriptSummary(name: String, path: String, exit: Int): String

    // File tools
    fun fileBinary(path: String): String
    fun fileRange(path: String, total: Int, offset: Int): String
    fun fileReadHeader(path: String, total: Int, start: Int, end: Int): String
    fun outputTruncatedReadMore(): String
    fun remainingLines(count: Int): String
    fun contentTooLarge(): String
    fun fileWritten(path: String, lines: Int, size: String): String
    fun summaryWritten(path: String): String
    fun editEmptyOld(): String
    fun editNotFound(path: String): String
    fun editAmbiguous(path: String, count: Int): String
    fun edited(path: String, count: Int): String
    fun summaryEdited(path: String): String
    fun directoryEmpty(path: String): String
    fun directoryHeader(path: String, count: Int): String
    fun omittedItems(count: Int): String
    fun noFilesMatched(pattern: String): String
    fun filesMatchedHeader(pattern: String, count: Int): String
    fun omittedFiles(count: Int): String
    fun invalidRegex(message: String?): String
    fun noContentMatched(pattern: String): String
    fun resultTruncated(): String
    fun matchesHeader(count: Int, max: Int): String
    fun deleteFailed(path: String): String
    fun fileDeleted(path: String): String

    // Shell
    /** P3-3：命令边界防护硬拦截时的提示；reason 为简短类别，不含敏感参数全文。 */
    fun shellBoundaryBlocked(reason: String): String
    fun shellUnsupported(): String
    fun jobsUnavailable(): String
    fun jobStarted(id: String, backend: String): String
    fun jobCommand(command: String): String
    fun jobHint(): String
    fun outputTruncated(): String
    fun shellHeader(backend: String, exit: Int, durationMs: Long, timedOut: Boolean): String
    fun shellSummary(backend: String, exit: Int): String
    fun backendUnavailable(): String
    fun shellBackendLabel(backend: String): String

    object Chinese : AgentStrings {
        override fun unknownTool(name: String) = "未知工具：$name"
        override fun noUserMessage() = "没有可处理的用户消息"
        override fun modelRequestFailed(message: String) = "模型请求失败：$message"
        override fun modelEmptyResponse() = "模型未返回任何内容"
        override fun responseInterrupted(message: String) = "响应中断：$message"
        override fun invalidToolArguments(raw: String) = "工具参数不是合法的 JSON：$raw"
        override fun maxRoundsReached(max: Int) =
            "已达到最大工具调用轮次（$max），已停止。可发送“继续”让 Agent 接着做。"

        override fun maxRoundsWithPendingTodos(max: Int, pending: Int) =
            "已达到最大工具调用轮次（$max），仍有 $pending 项待办未完成，任务已停止。可发送“继续”让 Agent 完成收尾。"

        override fun continuationNudge(remaining: Int, items: String) =
            "[系统·续跑指令] 你刚才给出了文字答复，但任务尚未完成——待办清单中仍有 $remaining 项未完成：\n" +
                "$items\n\n" +
                "请不要结束，也不要把它当作最终答复。现在继续调用工具，逐项完成上面的步骤：" +
                "必要时先用 read_file / grep 核实，用 edit_file / write_file 修改，用 todo_write 把已完成项标记为 completed。" +
                "注意：每轮只把刚完成的那一项改为 completed，不要一次性批量更新多项。" +
                "只有当所有待办项都 completed、并且已验证结果后，才可以给出最终答复。"

        override fun finalizationNudge(remaining: Int, items: String) =
            "[系统·收尾指令] 即将达到本任务的最大执行轮数，待办清单仍有 $remaining 项未完成：\n" +
                "$items\n\n" +
                "请立即停止新增检索与反复验证，本轮直接收尾：若工作已完成或已有足够依据，立刻调用 todo_write " +
                "将剩余项标记为 completed，随后输出最终答复；若确有无法完成的部分，简述具体原因后结束，不要继续无限验证。" +
                "此指令优先于「每次只更新一项」的约束，允许一次性把剩余项全部标为 completed。"

        override fun todoKickoffNudge() =
            "[系统·开工引导] 本次任务已经开始执行工具调用，属于多步任务。" +
                "请立即调用 todo_write 建立任务清单（列出剩余的关键步骤）。执行纪律（硬性要求，逐轮执行）：" +
                "① 开始某一项工作的当轮，先把该项标记为 in_progress；" +
                "② 某一项真正完成后的下一轮，立刻调用 todo_write 只把那一项改为 completed——每次只更新一项；" +
                "③ 严禁等到收尾时一次性批量更新多项，或恰在最终答复前整表刷新状态。" +
                "清单会在你收尾时被强制核对：清单未全部完成前不允许给出最终答复。" +
                "仅当本任务确实是单步操作时才可忽略本提醒。"

        override fun approvalDenied(name: String) =
            "用户拒绝了工具调用“$name”。不要重复相同操作，可改用其他方案或询问用户。"

        override fun toolTimeout(name: String) = "工具执行超时（10 分钟）：$name"
        override fun toolFailed(message: String?) = "工具执行失败：${message ?: "未知错误"}"
        override fun planBlocked(name: String) =
            "当前为 Plan 模式，不能执行修改或命令操作：$name。请先给出计划，等待切换到 Action 模式。"

        override fun readOnlyBlocked(name: String) = "当前为只读权限模式，已拒绝写入/执行操作：$name"
        override fun mcpCallFailed(message: String?) = "MCP 工具调用失败：${message.orEmpty()}"
        override fun mcpCallFailedSummary() = "MCP 调用失败"
        override fun mcpNotReady() = "MCP 服务器不存在或已禁用。"
        override fun skillToolBlocked(name: String, allowed: String) =
            "当前技能通过 allowed-tools 限制工具，不允许调用“$name”。本技能允许的工具：${allowed.ifBlank { "（空）" }}。请改用允许范围内的工具，或跳过该步骤。"
        override fun skillScriptNotFound(name: String, path: String) =
            "技能脚本不存在或路径越界：$name / $path。请用 read_skill_reference 确认脚本相对路径。"
        override fun skillScriptUnsupported(ext: String) =
            "不支持的脚本类型“.$ext”。仅支持 .sh / .py / .js。"
        override fun skillScriptInterpreterMissing(interpreter: String) =
            "未找到解释器 $interpreter。.py/.js 需要安装 Termux 及对应解释器；.sh 使用系统 toybox sh。"
        override fun skillScriptHeader(interpreter: String, exit: Int, durationMs: Long) =
            "[$interpreter] 退出码 $exit · ${durationMs}ms"
        override fun skillScriptSummary(name: String, path: String, exit: Int) =
            "$name/$path · 退出码 $exit"

        override fun fileBinary(path: String) = "无法读取二进制文件：$path"
        override fun fileRange(path: String, total: Int, offset: Int) =
            "文件 $path 共 $total 行，起始行 $offset 超出末尾。"

        override fun fileReadHeader(path: String, total: Int, start: Int, end: Int) =
            "文件：$path（共 $total 行，显示 $start-$end）\n"

        override fun outputTruncatedReadMore() = "…（输出过长已截断，请使用 offset/limit 分段读取）"
        override fun remainingLines(count: Int) = "…（还有 $count 行未显示）"
        override fun contentTooLarge() = "内容超过 2MB，拒绝写入。请拆分文件。"
        override fun fileWritten(path: String, lines: Int, size: String) =
            "已写入 $path（$lines 行，$size）"

        override fun summaryWritten(path: String) = "已写入 $path"
        override fun editEmptyOld() = "old_string 不能为空"
        override fun editNotFound(path: String) =
            "在 $path 中未找到 old_string。请先用 read_file 查看当前内容，并确保缩进与换行完全一致。"

        override fun editAmbiguous(path: String, count: Int) =
            "old_string 在 $path 中出现了 $count 次。请提供更多上下文使其唯一，或设置 replace_all=true。"

        override fun edited(path: String, count: Int) = "已编辑 $path（替换 $count 处）"
        override fun summaryEdited(path: String) = "已编辑 $path"
        override fun directoryEmpty(path: String) = "目录 $path 为空。"
        override fun directoryHeader(path: String, count: Int) = "目录：$path（$count 项）\n"
        override fun omittedItems(count: Int) = "…（其余 $count 项已省略）"
        override fun noFilesMatched(pattern: String) = "没有找到匹配 \"$pattern\" 的文件。"
        override fun filesMatchedHeader(pattern: String, count: Int) =
            "匹配 \"$pattern\" 的文件（$count）：\n"

        override fun omittedFiles(count: Int) = "…（其余 $count 个已省略）"
        override fun invalidRegex(message: String?) = "无效的正则表达式：${message.orEmpty()}"
        override fun noContentMatched(pattern: String) = "没有找到匹配 \"$pattern\" 的内容。"
        override fun resultTruncated() = "\n…（结果过长已截断）"
        override fun matchesHeader(count: Int, max: Int) = "共 $count 处匹配（最多显示 $max）：\n"
        override fun deleteFailed(path: String) = "删除失败：$path"
        override fun fileDeleted(path: String) = "已删除 $path"
        override fun shellBoundaryBlocked(reason: String) = "命令边界防护已拦截（$reason）。该操作超出允许的命令与工作区边界，无法通过审批放行。"
        override fun shellUnsupported() = "当前工作区不支持 Shell（SAF 目录且无法映射为本地路径）。"
        override fun jobsUnavailable() = "后台任务不可用。"
        override fun jobStarted(id: String, backend: String) = "已启动后台任务 $id（$backend）。\n"
        override fun jobCommand(command: String) = "命令：$command\n\n"
        override fun jobHint() =
            "不要用 sleep 轮询。继续处理其他步骤；需要结果时调用 job_output（wait=true 才会等待），" +
                "用 job_list 查看状态，用 job_kill 终止。任务完成时会在会话内通知。"

        override fun outputTruncated() = "\n…（输出已截断）"
        override fun shellHeader(backend: String, exit: Int, durationMs: Long, timedOut: Boolean) =
            "[$backend] 退出码 $exit · ${durationMs}ms" + if (timedOut) " · 已超时" else ""

        override fun shellSummary(backend: String, exit: Int) = "$backend · 退出码 $exit"
        override fun backendUnavailable() = "不可用"
        override fun shellBackendLabel(backend: String) =
            if (backend == "Built-in Shell") "本地终端" else backend
    }
}
