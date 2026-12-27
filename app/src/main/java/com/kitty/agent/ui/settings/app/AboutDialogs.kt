package com.kitty.agent.ui.settings.app

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kitty.agent.BuildConfig
import com.kitty.agent.R
import com.kitty.agent.data.UpdateInfo
import com.kitty.agent.ui.components.MiuixWindowDialog
import com.kitty.agent.ui.theme.DsTheme

@Composable
internal fun LicenseDialog(onDismiss: () -> Unit) {
    val colors = DsTheme.colors
    MiuixWindowDialog(
        title = "MIT License",
        onDismissRequest = onDismiss,
        dismissText = null,
        confirmText = stringResource(R.string.action_close),
        onConfirm = onDismiss,
    ) {
        Text(
            LICENSE_TEXT,
            fontSize = 10.5.sp,
            lineHeight = 16.sp,
            fontFamily = FontFamily.Monospace,
            color = colors.textSecondary,
        )
    }
}

@Composable
internal fun UpdateDialog(
    info: UpdateInfo,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
) {
    val colors = DsTheme.colors
    MiuixWindowDialog(
        title = stringResource(R.string.update_title),
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.update_later),
        confirmText = stringResource(R.string.update_download),
        onConfirm = onDownload,
    ) {
        Text(
            "v${info.version}",
            fontSize = 26.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.brand,
        )
        Text(
            stringResource(R.string.current_version, BuildConfig.VERSION_NAME.substringBefore('-')),
            fontSize = 11.sp,
            color = colors.textTertiary,
        )
        val title = info.title.trim()
        val redundantTitle = title.equals(info.version, ignoreCase = true) ||
            title.equals("v${info.version}", ignoreCase = true)
        if (title.isNotBlank() && !redundantTitle) {
            Spacer(Modifier.size(8.dp))
            Text(
                title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = colors.textPrimary,
            )
        }
        Spacer(Modifier.size(10.dp))
        val notes = info.notes
            .replace("**", "")
            .replace("`", "")
            .replace(Regex("(?m)^#{1,6}\\s*"), "")
            .trim()
        Text(
            notes.ifBlank { stringResource(R.string.no_release_notes) },
            fontSize = 11.5.sp,
            lineHeight = 18.sp,
            color = colors.textSecondary,
        )
    }
}

private const val LICENSE_TEXT = """MIT License

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE."""
