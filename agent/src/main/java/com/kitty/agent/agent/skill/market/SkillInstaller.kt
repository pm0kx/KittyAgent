package com.kitty.agent.agent.skill.market

import com.kitty.agent.agent.AgentTrace
import com.kitty.agent.agent.skill.SkillManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/**
 * 统一安装管线（与平台无关）：下载 → sha256 → 静态扫描 → 复用 SkillManager 落盘注册。
 * 下载支持 SkillHub 的 302→COS（OkHttp 默认跟随）与 ClawHub 的 ownerHandle 消歧 URL。
 */
class SkillInstaller(private val skillManager: SkillManager) {

    fun install(ref: InstallRef, hint: SecurityHint): Flow<InstallStage> = flow {
        val tag = "MarketInstall"
        AgentTrace.info(tag, "开始在线安装 url=${ref.downloadUrl} 安全等级=${hint.level}")
        emit(InstallStage.Resolving)
        val bytes = try {
            withContext(Dispatchers.IO) { MarketHttp.getBytes(ref.downloadUrl) }
        } catch (e: MarketHttpException) {
            val reason = "下载失败：HTTP ${e.code}"
            AgentTrace.warn(tag, reason, e)
            emit(InstallStage.Failed(reason))
            return@flow
        } catch (e: Exception) {
            val reason = "下载失败：${e.message ?: e.javaClass.simpleName}"
            AgentTrace.warn(tag, reason, e)
            emit(InstallStage.Failed(reason))
            return@flow
        }
        if (bytes.isEmpty()) {
            AgentTrace.warn(tag, "下载内容为空 url=${ref.downloadUrl}")
            emit(InstallStage.Failed("下载内容为空"))
            return@flow
        }
        emit(InstallStage.Downloading(100))
        AgentTrace.info(tag, "下载完成 bytes=${bytes.size}")

        // 记录 sha256（供上层展示/留档）
        val sha = withContext(Dispatchers.Default) { sha256(bytes) }

        emit(InstallStage.Scanning)
        val scan = withContext(Dispatchers.Default) { SecurityGate.scan(bytes) }
        // 静态扫描只提示不阻断；硬阻断由平台信号 + UI 二次确认负责。
        // 这里保留 blocked 字段以便未来策略收紧，当前仅携带 findings 给 UI。
        AgentTrace.info(
            tag,
            "安全扫描完成 sha256=$sha 命中提示=${scan.findings.size}${if (scan.findings.isNotEmpty()) "：${scan.findings.joinToString()}" else ""}",
        )

        emit(InstallStage.Extracting)
        emit(InstallStage.Registering)
        val result = withContext(Dispatchers.IO) {
            skillManager.importFromFile("market-skill.zip", bytes)
        }
        result.fold(
            onSuccess = { imported ->
                AgentTrace.info(tag, "在线安装成功 技能=${imported.imported} 覆盖=${imported.replaced}")
                emit(
                    InstallStage.Done(
                        skillNames = imported.imported,
                    )
                )
            },
            onFailure = { e ->
                val reason = "安装失败：${e.message ?: e.javaClass.simpleName}"
                AgentTrace.warn(tag, reason, e)
                emit(InstallStage.Failed(reason))
            },
        )
        // sha 当前仅计算留痕，未写入 Room（现有 SkillManager 为纯文件系统方案）。
        @Suppress("UNUSED_VARIABLE") val digest = sha
    }

    private fun sha256(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
