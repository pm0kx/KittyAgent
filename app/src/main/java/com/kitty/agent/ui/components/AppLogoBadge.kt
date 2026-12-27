package com.kitty.agent.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import com.kitty.agent.R

/**
 * 应用 Logo 徽标：与桌面启动器图标完全同源——
 * 渐变底（ic_launcher_background_gradient）+ 原色前景（ic_launcher_foreground，含青色神经网络）。
 * 用于版本介绍页、引导页等非启动器场景，避免白色 tint 导致前景配色失真。
 */
@Composable
fun AppLogoBadge(
    size: Dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.28f))
            .paint(painterResource(R.drawable.ic_launcher_background_gradient)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = null,
            tint = Color.Unspecified,
            modifier = Modifier.size(size),
        )
    }
}
