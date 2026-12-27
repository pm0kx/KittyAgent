package com.kitty.agent

import android.app.Application
import com.kitty.agent.data.AppContainer
import com.kitty.agent.data.log.AppLogger
import com.kitty.agent.data.log.CrashHandler
import com.kitty.agent.data.log.StartupInfo

class KittyAgentApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // 日志与崩溃捕获必须在其它组件初始化之前安装，尽早覆盖启动期异常。
        AppLogger.install(this)
        CrashHandler.install(this)
        AppLogger.i("App", "KittyAgent 启动")
        // container 先建好；构建本身只装配对象、异步迁移在 appScope 内进行，不阻塞启动日志。
        container = AppContainer(this)
        // 每次启动记录版本与内核信息，便于从日志确认运行的包。
        // 搜索引擎已改为优先级关系而非单一选中项，不再记录引擎配置日志。
        StartupInfo.log(this)
        StartupInfo.testSearchConnection(container.settings, container.web, container.appScope)
    }
}
