package com.kitty.agent.ui.files

import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.kitty.agent.agent.workspace.VfsException
import com.kitty.agent.agent.workspace.VirtualFileSystem
import com.kitty.agent.agent.workspace.normalizeRelative
import com.kitty.agent.ui.markdown.MarkdownText
import com.kitty.agent.ui.theme.DsColors
import com.kitty.agent.ui.theme.DsTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.util.Locale

internal enum class FileViewMode { READ, SOURCE }

/** Markdown 渲染阅读视图，复用聊天窗口的 Markdown 渲染器；scrollState 由调用方注入以便控制滚动。 */
@Composable
internal fun MarkdownPreview(
    content: String,
    modifier: Modifier = Modifier,
    scrollState: androidx.compose.foundation.ScrollState = rememberScrollState(),
) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        MarkdownText(markdown = content)
    }
}

/** HTML 渲染阅读视图：禁 JS、注入主题样式、支持同目录资源。 */
@Composable
internal fun HtmlPreview(
    content: String,
    path: String,
    vfs: VirtualFileSystem,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colors = DsTheme.colors
    val baseUrl = HtmlPreviewDocument.baseUrl(path)
    val html = HtmlPreviewDocument.inject(content, colors)
    // loadDataWithBaseURL 的 data 字符串本身作为指纹，避免重组时重复刷新导致滚动位置丢失。
    val documentKey = "$baseUrl\n$html"

    AndroidView(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background),
        factory = { ctx ->
            createPreviewWebView(ctx, vfs, colors).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
        },
        update = { webView ->
            if (webView.tag != documentKey) {
                webView.tag = documentKey
                webView.loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", null)
            }
        },
        onRelease = { it.destroy() },
    )
}

@Suppress("DEPRECATION")
private fun createPreviewWebView(
    context: Context,
    vfs: VirtualFileSystem,
    colors: DsColors,
): WebView = WebView(context).apply {
    setBackgroundColor(AndroidColor.TRANSPARENT)
    settings.apply {
        javaScriptEnabled = false
        domStorageEnabled = false
        allowFileAccess = false
        allowContentAccess = false
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        setSupportZoom(true)
        builtInZoomControls = false
        displayZoomControls = false
        useWideViewPort = false
        loadWithOverviewMode = false
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            forceDark = WebSettings.FORCE_DARK_OFF
        }
    }
    webViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest,
        ): WebResourceResponse? = HtmlPreviewDocument.intercept(request, vfs, colors)

        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest,
        ): Boolean {
            val url = request.url
            // 预览域内的 HTML 链接交给 WebView 自行加载，走 intercept 注入主题样式。
            if (url.host == HtmlPreviewDocument.PREVIEW_HOST) return false
            return runCatching {
                val scheme = url.scheme?.lowercase(Locale.ROOT).orEmpty()
                if (scheme == "http" || scheme == "https" || scheme == "mailto") {
                    val intent = Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    true
                } else {
                    true
                }
            }.getOrDefault(true)
        }
    }
}

internal object HtmlPreviewDocument {
    const val PREVIEW_HOST = "kitty.preview.local"
    internal const val ASSET_MAX_BYTES = 4 * 1024 * 1024

    /** 构造虚拟基址，使相对路径解析到工作区内对应文件。 */
    fun baseUrl(path: String): String {
        val parent = path.substringBeforeLast('/', "")
        val encoded = parent
            .split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { encodeSegment(it) }
        return if (encoded.isEmpty()) {
            "https://$PREVIEW_HOST/"
        } else {
            "https://$PREVIEW_HOST/$encoded/"
        }
    }

    private fun encodeSegment(segment: String): String = buildString {
        for (byte in segment.toByteArray(Charsets.UTF_8)) {
            val v = byte.toInt() and 0xFF
            val c = v.toChar()
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' ||
                c == '-' || c == '_' || c == '.' || c == '~'
            ) {
                append(c)
            } else {
                append('%').append("0123456789ABCDEF"[v ushr 4]).append("0123456789ABCDEF"[v and 0x0F])
            }
        }
    }

    /** 注入主题 CSS 与 viewport，移除原文档 charset 声明以匹配 UTF-8 读取。 */
    fun inject(source: String, colors: DsColors): String {
        val cleaned = source.replace(Regex("<meta[^>]*charset[^>]*>", RegexOption.IGNORE_CASE), "")
        val injection = "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
            "<style>${themeCss(colors)}</style>"
        val headTag = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(cleaned)
        return if (headTag != null) {
            val insertAt = headTag.range.last + 1
            cleaned.substring(0, insertAt) + injection + cleaned.substring(insertAt)
        } else {
            "<!doctype html><html><head>$injection</head><body>$cleaned</body></html>"
        }
    }

    fun themeCss(colors: DsColors): String = buildString {
        append(":root{color-scheme:").append(if (colors.dark) "dark" else "light").append(";}")
        append("html,body{margin:0;padding:16px;background:").append(cssColor(colors.background))
            .append(";color:").append(cssColor(colors.textPrimary))
            .append(";font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,'PingFang SC','Microsoft YaHei',sans-serif;")
            .append("font-size:16px;line-height:1.65;overflow-wrap:break-word;}")
        append("img,svg,video,canvas{max-width:100%;height:auto;}")
        append("a{color:").append(cssColor(colors.brand)).append(";text-decoration:underline;}")
        append("code{background:").append(cssColor(colors.inlineCode))
            .append(";padding:1px 5px;border-radius:4px;font-family:monospace;font-size:.9em;}")
        append("pre{background:").append(cssColor(colors.codeBackground))
            .append(";padding:12px;border-radius:8px;overflow-x:auto;}")
        append("pre code{background:transparent;padding:0;}")
        append("blockquote{margin:0 0 12px;padding:2px 0 2px 12px;border-left:3px solid ")
            .append(cssColor(colors.brand)).append(";color:").append(cssColor(colors.textSecondary)).append(";}")
        append("table{border-collapse:collapse;max-width:100%;display:block;overflow-x:auto;}")
        append("th,td{border:1px solid ").append(cssColor(colors.borderStrong))
            .append(";padding:6px 10px;text-align:left;}")
        append("th{background:").append(cssColor(colors.codeHeader)).append(";font-weight:600;}")
        append("hr{border:none;border-top:1px solid ").append(cssColor(colors.divider))
            .append(";margin:16px 0;}")
        append("h1,h2,h3,h4{line-height:1.35;margin:1.1em 0 .5em;}")
    }

    /** 拦截虚拟域下的相对资源；其余 http(s) 外链放行，file/content 一律拒绝。 */
    fun intercept(
        request: WebResourceRequest,
        vfs: VirtualFileSystem,
        colors: DsColors,
    ): WebResourceResponse? {
        val url = request.url
        val scheme = url.scheme?.lowercase(Locale.ROOT)
        if (scheme == "file" || scheme == "content") return emptyResponse(403)
        if (url.host != PREVIEW_HOST) return null

        val rawPath = url.path?.trimStart('/').orEmpty()
        val rel = try {
            normalizeRelative(rawPath)
        } catch (_: VfsException) {
            return emptyResponse(404)
        }
        if (rel == ".") return emptyResponse(404)

        return try {
            // shouldInterceptRequest 由 WebView 在后台线程调用。
            val bytes = runBlocking(Dispatchers.IO) { vfs.readBytes(rel, ASSET_MAX_BYTES) }
            val name = rel.substringAfterLast('/')
            val mime = mimeTypeOf(name)
            val body = if (previewTypeOf(name) == PreviewType.HTML) {
                inject(bytes.toString(Charsets.UTF_8), colors).toByteArray(Charsets.UTF_8)
            } else {
                bytes
            }
            WebResourceResponse(mime, "UTF-8", ByteArrayInputStream(body))
        } catch (_: Exception) {
            emptyResponse(404)
        }
    }

    private fun mimeTypeOf(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "svg" -> "image/svg+xml"
            "js", "mjs" -> "application/javascript"
            "css" -> "text/css"
            "html", "htm" -> "text/html"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: "application/octet-stream"
        }
    }

    private fun emptyResponse(code: Int): WebResourceResponse =
        WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
            .apply { setStatusCodeAndReasonPhrase(code, if (code == 403) "Forbidden" else "Not Found") }

    private fun cssColor(color: Color): String {
        val argb = (color.value and 0xFFFFFFFFu).toInt()
        val a = (argb ushr 24) and 0xFF
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return if (a == 0xFF) {
            "#${hex2(r)}${hex2(g)}${hex2(b)}"
        } else {
            "#${hex2(r)}${hex2(g)}${hex2(b)}${hex2(a)}"
        }
    }

    private fun hex2(value: Int): String = value.toString(16).padStart(2, '0')
}
