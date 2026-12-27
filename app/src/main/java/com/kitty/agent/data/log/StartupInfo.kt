package com.kitty.agent.data.log

import android.content.Context
import com.kitty.agent.agent.web.SearchEngine
import com.kitty.agent.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 启动信息日志：每次 App 启动把版本信息写入持久化日志，
 * 便于事后从日志直接确认运行的是哪个包，避免版本串台误判。
 *
 * 版本取 PackageManager 的 versionName/versionCode。
 */
object StartupInfo {

    private const val TAG = "StartupInfo"

    /**
     * 在 Application.onCreate 中 AppLogger.install 之后调用。
     * 所有读取都有 try 兜底，任何失败都不影响启动。
     */
    fun log(context: Context) {
        try {
            val appCtx = context.applicationContext
            val pi = try {
                appCtx.packageManager.getPackageInfo(appCtx.packageName, 0)
            } catch (_: Throwable) {
                null
            }
            val version = pi?.let { "${it.versionName} (code ${it.versionCode})" } ?: "unknown"
            val packageName = pi?.packageName ?: appCtx.packageName

            AppLogger.i(TAG, "===== KittyAgent 启动信息 =====")
            AppLogger.i(TAG, "版本: $version | 包名: $packageName")
            AppLogger.i(TAG, "==============================")
        } catch (t: Throwable) {
            // 日志设施绝不能让 App 崩溃
            AppLogger.w(TAG, "记录启动信息失败: ${t.message}")
        }
    }

    /**
     * 启动时连通性测试：仅当「联网搜索开启」且「启动时自动测试连接」开启时执行。
     * 对当前引擎做一次最小查询（1 条结果），用用户配置的超时时间作保护，
     * 结果只写入日志，不弹任何 UI 提示，不阻断启动。
     */
    fun testSearchConnection(
        settings: SettingsRepository,
        web: com.kitty.agent.agent.web.WebTools,
        scope: CoroutineScope,
    ) {
        scope.launch {
            try {
                val loaded = settings.settingsState.filterNotNull().first()
                if (!loaded.webSearchEnabled || !loaded.searchTestOnStartup) return@launch
                val id = loaded.searchEngine
                val engine = SearchEngine.from(id) ?: SearchEngine.DEEPSEEK
                // 多平台 Key：选中引擎的 Key 取自 engineKeys；未配置则测免 Key 链。
                val keyedKey = loaded.engineKeys[id].orEmpty()
                val timeoutMs = loaded.searchTimeoutSeconds.coerceIn(5, 120) * 1000L
                val max = loaded.searchMaxResults.coerceIn(1, 10)
                AppLogger.i(TAG, "启动时搜索连通性测试: 引擎=${engine.label}($id) 超时=${timeoutMs / 1000}s")
                // 查询串只用于探测通道可用性，取固定短词，避免携带任何用户数据。
                val query = "test"
                val ok = withTimeoutOrNull(timeoutMs) {
                    try {
                        if (keyedKey.isNotBlank()) {
                            val router = com.kitty.agent.agent.web.SearchRouter(
                                engine = engine,
                                searchApiKey = keyedKey,
                                deepseekKey = loaded.apiKey,
                                policy = com.kitty.agent.agent.web.SearchPolicy(maxResults = max),
                            )
                            router.searchMarkdown(query, 1).isNotBlank()
                        } else {
                            web.search(query, 1, loaded.tavilyApiKey).isNotBlank()
                        }
                    } catch (t: Throwable) {
                        AppLogger.w(TAG, "连通性测试请求失败: ${t.message}")
                        false
                    }
                }
                when (ok) {
                    true -> AppLogger.i(TAG, "启动时搜索连通性测试: 成功 (${engine.label})")
                    false -> AppLogger.w(TAG, "启动时搜索连通性测试: 失败 (${engine.label})，未返回结果")
                    null -> AppLogger.w(TAG, "启动时搜索连通性测试: 超时 (${engine.label})，超过 ${timeoutMs / 1000}s")
                }
            } catch (t: Throwable) {
                AppLogger.w(TAG, "执行启动时搜索连通性测试失败: ${t.message}")
            }
        }
    }
}
