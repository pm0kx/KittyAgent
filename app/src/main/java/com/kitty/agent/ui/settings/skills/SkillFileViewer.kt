package com.kitty.agent.ui.settings.skills

import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.kitty.agent.BuildConfig
import com.kitty.agent.R
import com.kitty.agent.agent.skill.SkillManager
import com.kitty.agent.agent.util.formatBytes
import com.kitty.agent.ui.settings.components.SettingsTopBar
import com.kitty.agent.ui.files.MarkdownPreview
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.theme.DsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 技能包内文件只读查看器：支持上一个/下一个文件连续浏览、Markdown 源码/预览切换、
 * 文本复制与二进制/超限文件分享。所有读取由调用方经 SkillManager 安全校验后提供。
 */
@Composable
internal fun SkillFileViewer(
    skillName: String,
    files: List<SkillManager.SkillFileEntry>,
    currentPath: String,
    onSelectPath: (String) -> Unit,
    onBack: () -> Unit,
    readFile: (String) -> SkillManager.SkillFileContent,
) {
    val colors = DsTheme.colors
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val browsable = remember(files) { files.filter { !it.isDirectory } }
    val index = browsable.indexOfFirst { it.relativePath == currentPath }
    val current = browsable.getOrNull(index)

    var content by remember(currentPath) { mutableStateOf<SkillManager.SkillFileContent>(SkillManager.SkillFileContent.NotFound) }
    var loading by remember(currentPath) { mutableStateOf(true) }
    var preview by remember(currentPath) { mutableStateOf(false) }

    LaunchedEffect(currentPath) {
        loading = true
        val result = withContext(Dispatchers.IO) { readFile(currentPath) }
        content = result
        loading = false
    }

    val isMarkdown = currentPath.endsWith(".md", ignoreCase = true) ||
        currentPath.endsWith(".markdown", ignoreCase = true)
    val canCopy = content is SkillManager.SkillFileContent.Text
    val canShare = content is SkillManager.SkillFileContent.Binary ||
        content is SkillManager.SkillFileContent.TooLarge

    fun step(delta: Int) {
        if (browsable.isEmpty()) return
        val base = if (index < 0) 0 else index
        val next = (base + delta + browsable.size) % browsable.size
        onSelectPath(browsable[next].relativePath)
    }

    fun shareCurrent() {
        val rel = current?.relativePath ?: currentPath
        val safeRel = rel.replace("\\", "/").trimStart('/')
        if (safeRel.contains("..")) return
        val sourceFile = runCatching {
            val root = File(File(context.filesDir, "skills"), skillName).canonicalFile.toPath()
            val target = File(root.toFile(), safeRel).canonicalFile.toPath()
            if (!target.startsWith(root)) return
            target.toFile()
        }.getOrNull() ?: return
        shareSkillFile(context, sourceFile, current?.name ?: sourceFile.name)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .safeBottomPadding(),
    ) {
        SettingsTopBar(
            title = current?.name ?: stringResource(R.string.skill_file_viewer_title),
            onBack = onBack,
            action = {
                when {
                    canCopy -> TextButton(onClick = {
                        clipboard.setText(AnnotatedString((content as SkillManager.SkillFileContent.Text).text))
                        android.widget.Toast.makeText(
                            context,
                            R.string.skill_file_copied,
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }) {
                        Text(stringResource(R.string.skill_file_copy), color = colors.brand, fontSize = 13.sp)
                    }
                    canShare -> TextButton(onClick = { shareCurrent() }) {
                        Text(stringResource(R.string.skill_file_share), color = colors.brand, fontSize = 13.sp)
                    }
                }
            },
        )

        // 上一个 / 下一个文件切换条：无需退回详情页即可连续浏览整套技能文件。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { step(-1) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) {
                Text("‹ ${stringResource(R.string.skill_file_prev)}", color = colors.brand, fontSize = 12.sp)
            }
            Text(
                text = if (index >= 0) "${index + 1}/${browsable.size} · $currentPath" else currentPath,
                fontSize = 10.5.sp,
                color = colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { step(1) }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) {
                Text("${stringResource(R.string.skill_file_next)} ›", color = colors.brand, fontSize = 12.sp)
            }
        }

        // 元信息条
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.sidebar)
                .padding(horizontal = 16.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val sizeText = when (content) {
                is SkillManager.SkillFileContent.Text -> formatBytes((content as SkillManager.SkillFileContent.Text).size)
                is SkillManager.SkillFileContent.Binary -> formatBytes((content as SkillManager.SkillFileContent.Binary).size)
                is SkillManager.SkillFileContent.TooLarge -> formatBytes((content as SkillManager.SkillFileContent.TooLarge).size)
                SkillManager.SkillFileContent.NotFound -> current?.size?.let { formatBytes(it) }.orEmpty()
            }
            val lineCount = (content as? SkillManager.SkillFileContent.Text)?.text?.lineSequence()?.count()
            val typeLabel = when (content) {
                is SkillManager.SkillFileContent.Text -> stringResource(
                    if (isMarkdown) R.string.skill_file_type_markdown else R.string.skill_file_type_text,
                )
                is SkillManager.SkillFileContent.Binary -> stringResource(R.string.skill_file_type_binary)
                is SkillManager.SkillFileContent.TooLarge -> stringResource(R.string.skill_file_type_large)
                SkillManager.SkillFileContent.NotFound -> ""
            }
            Text(
                text = listOfNotNull(
                    sizeText.takeIf { it.isNotBlank() },
                    lineCount?.let { stringResource(R.string.skill_file_line_count, it) },
                    typeLabel.takeIf { it.isNotBlank() },
                ).joinToString(" · "),
                fontSize = 10.5.sp,
                color = colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }

        // Markdown 源码 / 预览切换
        val text = content as? SkillManager.SkillFileContent.Text
        if (isMarkdown && text != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(colors.card)
                        .padding(3.dp),
                ) {
                    listOf(false to R.string.skill_file_source, true to R.string.skill_file_preview).forEach { (mode, label) ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (preview == mode) colors.layer else Color.Transparent)
                                .clickable { preview = mode }
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                        ) {
                            Text(
                                stringResource(label),
                                fontSize = 11.sp,
                                fontWeight = if (preview == mode) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (preview == mode) colors.textPrimary else colors.textSecondary,
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(stringResource(R.string.skill_file_readonly), fontSize = 10.5.sp, color = colors.textTertiary)
            }
        }

        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.skill_file_loading), fontSize = 12.sp, color = colors.textTertiary)
            }
        } else if (text != null && !(isMarkdown && preview)) {
            // 带行号的源码视图，用 LazyColumn 避免大文件一次性组合导致卡顿。
            val lines = remember(text.text) { text.text.split('\n') }
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.codeBackground),
            ) {
                itemsIndexed(lines) { i, line ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = (i + 1).toString(),
                            fontSize = 10.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = colors.textTertiary,
                            textAlign = TextAlign.Right,
                            modifier = Modifier.width(30.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = line.ifEmpty { " " },
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        } else if (text != null && isMarkdown && preview) {
            MarkdownPreview(content = text.text, modifier = Modifier.fillMaxSize())
        } else {
            SkillFileStateView(
                content = content,
                name = current?.name ?: currentPath.substringAfterLast('/'),
                path = currentPath,
                onShare = { shareCurrent() },
            )
        }
    }
}

@Composable
private fun SkillFileStateView(
    content: SkillManager.SkillFileContent,
    name: String,
    path: String,
    onShare: () -> Unit,
) {
    val colors = DsTheme.colors
    val (icon, title, desc, showShare) = when (content) {
        is SkillManager.SkillFileContent.Binary -> Quadruple(
            "BIN",
            stringResource(R.string.skill_file_binary_title),
            stringResource(R.string.skill_file_binary_desc, name, formatBytes(content.size)),
            true,
        )
        is SkillManager.SkillFileContent.TooLarge -> Quadruple(
            ">1M",
            stringResource(R.string.skill_file_too_large_title),
            stringResource(R.string.skill_file_too_large_desc, path, formatBytes(content.size)),
            true,
        )
        else -> Quadruple(
            "!",
            stringResource(R.string.skill_file_not_found),
            path,
            false,
        )
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(colors.card)
                .border(1.dp, colors.border, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(icon, fontFamily = FontFamily.Monospace, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = colors.textSecondary)
        }
        Spacer(Modifier.height(14.dp))
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
        Spacer(Modifier.height(6.dp))
        Text(
            desc,
            fontSize = 11.5.sp,
            lineHeight = 18.sp,
            color = colors.textTertiary,
            textAlign = TextAlign.Center,
        )
        if (showShare) {
            Spacer(Modifier.height(18.dp))
            Button(
                onClick = onShare,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.brand, contentColor = Color.White),
            ) {
                Text(stringResource(R.string.skill_file_open_with), fontSize = 12.sp)
            }
        }
    }
}

private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

/** 把技能包内文件复制到 cache/share/ 后经 FileProvider 分享，复用工作区文件页的分享口径。 */
private fun shareSkillFile(context: android.content.Context, file: File, displayName: String) {
    val max = 64 * 1024 * 1024L
    if (file.length() > max) {
        android.widget.Toast.makeText(context, R.string.skill_file_share_too_large, android.widget.Toast.LENGTH_SHORT).show()
        return
    }
    val shareDir = File(context.cacheDir, "share").apply { mkdirs() }
    val safeName = displayName.replace('/', '_').replace('\u0000', '_').ifBlank { "shared_file" }
    val target = File(shareDir, safeName)
    file.copyTo(target, overwrite = true)
    val uri = FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.fileprovider", target)
    val ext = displayName.substringAfterLast('.', "")
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase()) ?: "application/octet-stream"
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, displayName)
        clipData = android.content.ClipData.newRawUri(displayName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(Intent.createChooser(intent, context.getString(R.string.skill_file_share))) }
        .onFailure {
            android.widget.Toast.makeText(context, R.string.skill_file_share_failed, android.widget.Toast.LENGTH_SHORT).show()
        }
}
