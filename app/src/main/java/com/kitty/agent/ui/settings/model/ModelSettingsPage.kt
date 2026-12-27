package com.kitty.agent.ui.settings.model

import com.kitty.agent.R
import com.kitty.agent.agent.llm.ModelCatalog
import com.kitty.agent.agent.ReasoningEffort
import com.kitty.agent.data.AppSettings
import com.kitty.agent.data.ModelProvider
import com.kitty.agent.data.activeProvider
import com.kitty.agent.data.normalizeActiveProvider
import com.kitty.agent.ui.components.MiuixDeleteDialog
import com.kitty.agent.ui.components.MiuixTextField
import com.kitty.agent.ui.reasoningEffortLabel
import com.kitty.agent.ui.safeBottomPadding
import com.kitty.agent.ui.theme.DsTheme
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.kitty.agent.ui.settings.components.SectionLabel
import com.kitty.agent.ui.settings.components.SettingsGroup


@Composable
internal fun ReasoningEffortSelector(
    current: ReasoningEffort?,
    allowAuto: Boolean = false,
    onSelect: (ReasoningEffort?) -> Unit,
) {
    SectionLabel(stringResource(R.string.reasoning_effort))
    SettingsGroup(padding = 14.dp) {
        ReasoningEffortControl(current, allowAuto, onSelect)
    }
}

@Composable
internal fun ReasoningEffortControl(
    current: ReasoningEffort?,
    allowAuto: Boolean,
    onSelect: (ReasoningEffort?) -> Unit,
) {
    val colors = DsTheme.colors
    val options = if (allowAuto) listOf(null) + ReasoningEffort.entries else ReasoningEffort.entries
    val selectedBackground = if (colors.dark) Color.White.copy(alpha = 0.14f) else colors.layer
    val selectedIndex = options.indexOf(current).coerceAtLeast(0)
    val animatedIndex by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "reasoningEffort",
    )
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(colors.card)
            .padding(3.dp),
    ) {
        val segmentWidth = maxWidth / options.size
        Box(
            modifier = Modifier
                .graphicsLayer {
                    translationX = segmentWidth.toPx() * animatedIndex
                }
                .width(segmentWidth)
                .height(36.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(selectedBackground),
        )
        Row(Modifier.fillMaxSize()) {
            options.forEach { effort ->
                val selected = current == effort
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .selectable(selected = selected, onClick = { onSelect(effort) }),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (effort == null) stringResource(R.string.subagent_effort_auto) else reasoningEffortLabel(effort),
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                        color = if (selected) colors.textPrimary else colors.textSecondary,
                    )
                }
            }
        }
    }
}
