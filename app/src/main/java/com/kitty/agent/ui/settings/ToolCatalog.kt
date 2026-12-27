package com.kitty.agent.ui.settings

import androidx.annotation.StringRes
import com.kitty.agent.R

data class BuiltinToolInfo(
    val name: String,
    @StringRes val labelRes: Int,
    @StringRes val descriptionRes: Int,
    /** 系统必需工具：始终启用，设置页开关锁定且不可关闭。 */
    val locked: Boolean = false,
)

data class BuiltinToolGroup(
    @StringRes val titleRes: Int,
    val tools: List<BuiltinToolInfo>,
)

/**
 * 内置工具目录。名称必须与 `AgentRunner` 注册时使用的工具名一致。
 */
object ToolCatalog {

    val groups: List<BuiltinToolGroup> = listOf(
        BuiltinToolGroup(
            R.string.group_files,
            listOf(
                BuiltinToolInfo("read_file", R.string.tool_read_file, R.string.tool_read_file_desc),
                BuiltinToolInfo("write_file", R.string.tool_write_file, R.string.tool_write_file_desc),
                BuiltinToolInfo("edit_file", R.string.tool_edit_file, R.string.tool_edit_file_desc),
                BuiltinToolInfo("list_dir", R.string.tool_list_dir, R.string.tool_list_dir_desc),
                BuiltinToolInfo("glob", R.string.tool_glob, R.string.tool_glob_desc),
                BuiltinToolInfo("grep", R.string.tool_grep, R.string.tool_grep_desc),
                BuiltinToolInfo("delete_file", R.string.tool_delete_file, R.string.tool_delete_file_desc),
            ),
        ),
        BuiltinToolGroup(
            R.string.group_exec,
            listOf(
                BuiltinToolInfo("run_shell", R.string.tool_run_shell, R.string.tool_run_shell_desc),
                BuiltinToolInfo("job_list", R.string.tool_job_list, R.string.tool_job_list_desc, locked = true),
                BuiltinToolInfo("job_output", R.string.tool_job_output, R.string.tool_job_output_desc, locked = true),
                BuiltinToolInfo("job_kill", R.string.tool_job_kill, R.string.tool_job_kill_desc),
            ),
        ),
        BuiltinToolGroup(
            R.string.group_web,
            listOf(
                BuiltinToolInfo("web_search", R.string.tool_web_search, R.string.tool_web_search_desc),
                BuiltinToolInfo("web_fetch", R.string.tool_web_fetch, R.string.tool_web_fetch_desc),
            ),
        ),
        BuiltinToolGroup(
            R.string.group_collab,
            listOf(
                BuiltinToolInfo("todo_write", R.string.tool_todo_write, R.string.tool_todo_write_desc),
                BuiltinToolInfo("task", R.string.tool_task, R.string.tool_task_desc),
                BuiltinToolInfo("ask_user", R.string.tool_ask_user, R.string.tool_ask_user_desc, locked = true),
            ),
        ),
        BuiltinToolGroup(
            R.string.group_skills,
            listOf(
                BuiltinToolInfo("use_skill", R.string.tool_use_skill, R.string.tool_use_skill_desc, locked = true),
                BuiltinToolInfo("read_skill_reference", R.string.tool_read_skill_reference, R.string.tool_read_skill_reference_desc, locked = true),
                BuiltinToolInfo("create_skill", R.string.tool_create_skill, R.string.tool_create_skill_desc, locked = true),
                BuiltinToolInfo("run_skill_script", R.string.tool_run_skill_script, R.string.tool_run_skill_script_desc),
            ),
        ),
        BuiltinToolGroup(
            R.string.group_memory,
            listOf(
                BuiltinToolInfo("save_memory", R.string.tool_save_memory, R.string.tool_save_memory_desc, locked = true),
                BuiltinToolInfo("memory_list", R.string.tool_memory_list, R.string.tool_memory_list_desc),
                BuiltinToolInfo("memory_search", R.string.tool_memory_search, R.string.tool_memory_search_desc),
                BuiltinToolInfo("memory_delete", R.string.tool_memory_delete, R.string.tool_memory_delete_desc),
                BuiltinToolInfo("history_recall", R.string.tool_history_recall, R.string.tool_history_recall_desc),
            ),
        ),
    )

    val all: List<BuiltinToolInfo> = groups.flatMap { it.tools }
}
