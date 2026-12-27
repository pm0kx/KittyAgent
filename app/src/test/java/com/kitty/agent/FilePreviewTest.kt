package com.kitty.agent

import com.kitty.agent.ui.files.HtmlPreviewDocument
import com.kitty.agent.ui.files.PreviewType
import com.kitty.agent.ui.files.previewTypeOf
import com.kitty.agent.ui.theme.LightDsColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilePreviewTest {

    @Test
    fun previewTypeOnlyMatchesMarkdownAndHtml() {
        assertEquals(PreviewType.MARKDOWN, previewTypeOf("README.md"))
        assertEquals(PreviewType.MARKDOWN, previewTypeOf("notes.MARKDOWN"))
        assertEquals(PreviewType.HTML, previewTypeOf("index.html"))
        assertEquals(PreviewType.HTML, previewTypeOf("page.HTM"))
        assertNull(previewTypeOf("notes.mdx"))
        assertNull(previewTypeOf("app.js"))
        assertNull(previewTypeOf(".md"))
        assertNull(previewTypeOf("LICENSE"))
    }

    @Test
    fun baseUrlMapsRelativeResourcesToWorkspace() {
        assertEquals("https://kitty.preview.local/", HtmlPreviewDocument.baseUrl("index.html"))
        assertEquals("https://kitty.preview.local/docs/", HtmlPreviewDocument.baseUrl("docs/index.html"))
        assertEquals(
            "https://kitty.preview.local/%E6%8A%A5%E5%91%8A/a%20b/",
            HtmlPreviewDocument.baseUrl("报告/a b/page.html"),
        )
    }

    @Test
    fun injectAddsThemeAndViewportIntoHead() {
        val html = "<!doctype html><html><head><meta charset=\"utf-8\"><title>T</title></head><body>Hi</body></html>"
        val result = HtmlPreviewDocument.inject(html, LightDsColors)
        assertTrue(result.contains("<meta name=\"viewport\""))
        assertTrue(result.contains("<style>:root{color-scheme:light;}"))
        assertTrue(result.contains("<title>T</title>"))
        assertFalse(result.contains("charset="))
    }

    @Test
    fun injectWrapsHtmlFragment() {
        val result = HtmlPreviewDocument.inject("<h1>Hello</h1>", LightDsColors)
        assertTrue(result.startsWith("<!doctype html><html><head>"))
        assertTrue(result.contains("<body><h1>Hello</h1></body></html>"))
    }

    @Test
    fun themeCssMatchesLightAndDarkScheme() {
        assertTrue(HtmlPreviewDocument.themeCss(LightDsColors).contains(":root{color-scheme:light;}"))
        assertTrue(
            HtmlPreviewDocument.themeCss(LightDsColors.copy(dark = true))
                .contains(":root{color-scheme:dark;}"),
        )
    }
}
