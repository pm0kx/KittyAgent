package com.kitty.agent.ui.files

import java.util.Locale

/** 文件页编辑器的最大打开大小，避免把超大文件读进 Compose 文本编辑器导致卡死。 */
internal const val MAX_EDITABLE_FILE_BYTES = 1_048_576L

/**
 * 文件页只打开可编辑的文本/代码格式。
 * 二进制、图片、压缩包、Office/PDF 等一律不进入编辑器。
 */
private val editableExtensions = setOf(
    // 纯文本与文档
    "txt", "text", "md", "markdown", "mdx", "rst", "adoc", "tex", "bib",
    // 配置与数据
    "json", "jsonc", "json5", "yaml", "yml", "toml", "ini", "cfg", "conf",
    "properties", "env", "xml", "xsd", "xsl", "xslt", "csv", "tsv", "log",
    "lock", "mod", "sum", "plist", "ipynb",
    // Web 与前端
    "html", "htm", "css", "scss", "sass", "less", "js", "mjs", "cjs", "jsx",
    "ts", "tsx", "vue", "svelte", "astro", "graphql", "gql", "svg",
    // JVM / Android
    "kt", "kts", "java", "groovy", "gradle", "scala", "sc", "clj", "cljs", "cljc",
    // 其他常用语言
    "py", "pyw", "rb", "php", "go", "rs", "c", "h", "cc", "cpp", "cxx", "hpp", "hh",
    "cs", "swift", "m", "mm", "dart", "lua", "r", "pl", "pm", "ex", "exs", "erl", "hrl",
    "sh", "bash", "zsh", "fish", "bat", "cmd", "ps1", "psm1", "sql", "diff", "patch",
    "proto", "mk", "cmake", "ninja",
    // 常见项目点文件
    "gitignore", "gitattributes", "editorconfig", "npmrc", "yarnrc",
    "prettierrc", "eslintrc", "babelrc", "dockerignore",
)

/** 无扩展名但明确是文本的常见文件名。 */
private val editableNames = setOf(
    "makefile", "dockerfile", "license", "licence", "readme", "changelog", "changes",
    "authors", "notice", "contributing", "codeowners", "security", "gradlew",
    "procfile", "gemfile", "rakefile", "podfile", "vagrantfile",
    ".gitignore", ".gitattributes", ".editorconfig", ".npmrc", ".yarnrc",
    ".prettierrc", ".eslintrc", ".babelrc", ".dockerignore", ".env",
)

internal fun isEditableTextFile(name: String, size: Long): Boolean =
    size <= MAX_EDITABLE_FILE_BYTES && isEditableTextName(name)

internal fun isEditableTextName(name: String): Boolean {
    val lower = name.lowercase(Locale.ROOT)
    if (lower in editableNames) return true
    if (lower.startsWith(".env.")) return true
    val extension = lower.substringAfterLast('.', "")
    return extension.isNotEmpty() && extension != lower && extension in editableExtensions
}

/** 文件阅读器支持的渲染预览类型。 */
internal enum class PreviewType { MARKDOWN, HTML }

private val markdownPreviewExtensions = setOf("md", "markdown")
private val htmlPreviewExtensions = setOf("html", "htm")

/** 判断文件是否支持渲染阅读模式；其余可编辑文件只显示源码。 */
internal fun previewTypeOf(name: String): PreviewType? {
    val lower = name.lowercase(Locale.ROOT)
    val dotIndex = lower.lastIndexOf('.')
    // 排除无扩展名以及 ".md" 这类纯点文件。
    if (dotIndex <= 0 || dotIndex == lower.lastIndex) return null
    val extension = lower.substring(dotIndex + 1)
    return when (extension) {
        in markdownPreviewExtensions -> PreviewType.MARKDOWN
        in htmlPreviewExtensions -> PreviewType.HTML
        else -> null
    }
}
