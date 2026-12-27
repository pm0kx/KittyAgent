package com.kitty.agent.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.kitty.agent.R
import com.kitty.agent.ui.theme.DsTheme
import kotlinx.coroutines.launch

/**
 * 浮动按钮：轮廓样式的向下箭头图标（无底框），点击把指定滚动状态瞬时滚到内容底部。
 * 内容已到底或一屏内能显示完（无滚动空间）时自动隐藏。
 * 注意：用 scrollTo 而非 animateScrollTo——按钮滚到底后会因 canScrollForward=false
 * 从组合中移除，其内部协程作用域随之取消，动画滚动会在中途被打断导致“点击无反应”。
 * 用于诊断日志查看页与文件详情页的长内容快速到底。
 */
@Composable
fun ScrollToEndButton(
    scroll: androidx.compose.foundation.ScrollState,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Outlined.ArrowDownward,
) {
    // 已经滚到底，或内容不足一屏（maxValue=0）：无滚动空间则不显示。
    if (!scroll.canScrollForward) return
    val colors = DsTheme.colors
    val scope = rememberCoroutineScope()
    Box(
        modifier = modifier
            .zIndex(1f)
            .size(44.dp)
            .clickable { scope.launch { scroll.scrollTo(scroll.maxValue) } },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = stringResource(R.string.scroll_to_bottom),
            tint = colors.textSecondary,
            modifier = Modifier.size(24.dp),
        )
    }
}
