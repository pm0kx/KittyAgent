package com.kitty.agent.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/**
 * 集中式「覆盖层失效」信号：页面路由切换、抽屉打开、搜索覆盖层或工作区弹层变化时递增。
 *
 * 所有非模态弹层（Popup 系）通过 [OverlayDismissEffect] 订阅该信号，
 * 上下文一切换即自动关闭，避免逐个弹层散落 onDismiss 造成遗漏。
 */
val LocalOverlayEpoch = compositionLocalOf { 0 }

/**
 * 监听 [LocalOverlayEpoch] 变化并执行 [onDismiss]。
 * 首次组合不触发，避免弹层刚打开就被关闭；后续每次上下文切换都会回调。
 */
@Composable
fun OverlayDismissEffect(onDismiss: () -> Unit) {
    val epoch = LocalOverlayEpoch.current
    val seen = remember { mutableIntStateOf(epoch) }
    val dismiss = rememberUpdatedState(onDismiss)
    LaunchedEffect(epoch) {
        if (seen.intValue != epoch) {
            seen.intValue = epoch
            dismiss.value()
        }
    }
}
