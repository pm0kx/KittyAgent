package com.kitty.agent.data.log

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.PrintWriter
import java.io.StringWriter

/**
 * 全局未捕获异常处理器：App 闪退时把完整堆栈写入持久化日志，用于事后定位。
 *
 * 关键点：
 * - 保存系统默认 handler；写完日志后交还给它，保证崩溃行为与系统一致（不吞异常、不无限重启）。
 * - install 幂等，避免重复包裹导致递归。
 * - 自身所有逻辑都用 try 兜底，绝不在崩溃路径上再次抛异常。
 */
class CrashHandler private constructor(
    private val context: Context,
    private val defaultHandler: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        // Koog 1.4.0 + OkHttp 5.x 已知缺陷：SSE 失败回调里读取被剥离的
        // UnreadableResponseBody 抛 IllegalStateException，发生在 OkHttp 回调线程。
        // 该异常不代表 App 逻辑错误，且 Koog 内部已跳过 callbackFlow 关闭，
        // 交由默认 handler 会造成闪退。这里记录后发信号让上层快速失败并抑制退出。
        if (isKoogSseBodyCrash(throwable)) {
            try {
                AppLogger.e(
                    TAG,
                    "已抑制 Koog SSE 传输层缺陷导致的后台线程异常（不杀进程）：" +
                        "${throwable.message}(thread=${thread.name})",
                    throwable,
                )
                com.kitty.agent.agent.llm.SseFailureSignal.reportTransport(
                    throwable.message ?: "Unreadable ResponseBody",
                )
            } catch (t: Throwable) {
                Log.e(TAG, "处理 Koog SSE 异常失败: ${t.message}")
            }
            return
        }
        try {
            val sw = StringWriter()
            val pw = PrintWriter(sw)
            throwable.printStackTrace(pw)
            pw.flush()

            val sb = StringBuilder()
            sb.append("========== 应用崩溃 ==========\n")
            sb.append("线程: ").append(thread.name).append(" (id=").append(thread.id).append(")\n")
            sb.append("异常: ").append(throwable.javaClass.name).append("\n")
            sb.append("消息: ").append(throwable.message ?: "(null)").append("\n")
            sb.append("设备: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" | Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
            try {
                val pi = context.packageManager.getPackageInfo(context.packageName, 0)
                sb.append("版本: ").append(pi.versionName).append(" (").append(pi.versionCode).append(")\n")
            } catch (_: Throwable) {
            }
            sb.append("发生时间: ").append(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US)
                .format(java.util.Date())).append("\n")
            sb.append("--- 堆栈 ---\n").append(sw.toString())

            // cause 链
            var cause = throwable.cause
            var depth = 0
            while (cause != null && depth < 8) {
                sb.append("\n--- Caused by (").append(depth + 1).append(") ---\n")
                val csw = StringWriter()
                val cpw = PrintWriter(csw)
                cause.printStackTrace(cpw)
                cpw.flush()
                sb.append(csw.toString())
                cause = cause.cause
                depth++
            }
            sb.append("================================\n")

            // AppLogger.e 会再附一遍 throwable 堆栈；这里 msg 已含完整堆栈，故不重复传 throwable
            // 崩溃报告是有意的多行结构化文本，用 eMultiline 保留换行便于排查
            AppLogger.eMultiline(TAG, sb.toString())
        } catch (t: Throwable) {
            Log.e(TAG, "写入崩溃日志失败: ${t.message}")
        } finally {
            // 交还系统默认 handler（弹崩溃对话框 / 生成 tombstone）。若没有默认 handler 则杀进程。
            try {
                if (defaultHandler != null) {
                    defaultHandler.uncaughtException(thread, throwable)
                } else {
                    android.os.Process.killProcess(android.os.Process.myPid())
                    kotlin.system.exitProcess(1)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "委托默认崩溃处理器失败: ${t.message}")
            }
        }
    }

    companion object {
        private const val TAG = "CrashHandler"
        private var installed = false

        /**
         * 精确识别 Koog/OkHttp 的 SSE body 缺陷：异常类型为 IllegalStateException，
         * 且消息含 OkHttp 特有的 "Unreadable ResponseBody"。
         *
         * 关键教训（v1.5.2 闪退根因）：旧实现还要求堆栈类名含 OkHttpKoogHttpClient /
         * okhttp3.internal 等。release 开启 R8 压缩后这些类名被混淆成 L4.b、K4.E 之流，
         * 条件失效 → 抑制逻辑没生效 → 异常交还系统默认 handler 导致闪退。
         * 因此这里【不再依赖任何类名】，只认类型 + 消息这两个稳定特征：
         * "Unreadable ResponseBody! ... bodies that are stripped" 是 OkHttp 内部固定文案，
         * 业务代码不可能产生，单靠它已足够精确，不会掩盖真实崩溃。
         */
        internal fun isKoogSseBodyCrash(t: Throwable): Boolean {
            if (t !is IllegalStateException) return false
            val msg = t.message ?: return false
            if (!msg.contains("Unreadable ResponseBody", ignoreCase = true)) return false
            // 二次确认：OkHttp 该异常固定附带 stripped-body 说明串（字符串常量，不受混淆影响）。
            // 作为容错，只要消息与类型匹配即判定；附加串仅用于日志说明，不作为硬门槛。
            return true
        }

        /** 幂等安装。在 Application.onCreate 中 AppLogger.install 之后调用。 */
        @Synchronized
        fun install(context: Context) {
            if (installed) return
            try {
                val current = Thread.getDefaultUncaughtExceptionHandler()
                // 避免重复包裹（例如测试环境已安装过自定义 handler）
                if (current is CrashHandler) {
                    installed = true
                    return
                }
                Thread.setDefaultUncaughtExceptionHandler(
                    CrashHandler(context.applicationContext, current),
                )
                installed = true
                AppLogger.i(TAG, "全局崩溃捕获已安装")
            } catch (t: Throwable) {
                Log.w(TAG, "安装崩溃捕获失败: ${t.message}")
            }
        }
    }
}
