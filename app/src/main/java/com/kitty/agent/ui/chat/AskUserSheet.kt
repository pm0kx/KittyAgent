package com.kitty.agent.ui.chat

import com.kitty.agent.agent.tool.AskUserRequest
import com.kitty.agent.R
import com.kitty.agent.ui.theme.DsTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kitty.agent.ui.safeBottomPadding

/**
 * ask_user 工具的用户提问弹窗：展示问题正文 + 推荐选项（点选即答）+ 可选自定义输入框。
 * 关闭弹窗 = 取消提问（answer 为 null，模型收到「用户未作答」口径）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AskUserSheet(
    request: AskUserRequest,
    onAnswer: (String?) -> Unit,
) {
    val colors = DsTheme.colors
    var customText by remember(request) { mutableStateOf("") }
    val sheetHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).dp
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = { onAnswer(null) },
        sheetState = sheetState,
        containerColor = colors.background,
        contentColor = colors.textPrimary,
        dragHandle = { BottomSheetDefaults.DragHandle(color = colors.borderStrong) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = sheetHeight)
                .safeBottomPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Text(
                text = stringResource(R.string.chat_ask_user_title),
                fontSize = 11.sp,
                color = colors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.padding(top = 6.dp))
            Text(
                text = request.question,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 22.sp,
                color = colors.textPrimary,
            )
            if (request.options.isNotEmpty()) {
                Spacer(Modifier.padding(top = 14.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    request.options.forEach { option ->
                        Text(
                            text = option,
                            fontSize = 13.5.sp,
                            color = colors.textPrimary,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.card)
                                .border(1.dp, colors.border, RoundedCornerShape(10.dp))
                                .clickable { onAnswer(option) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                        )
                    }
                }
            }
            if (request.allowCustom) {
                Spacer(Modifier.padding(top = 14.dp))
                Text(
                    text = stringResource(R.string.chat_ask_user_custom_hint),
                    fontSize = 11.sp,
                    color = colors.textTertiary,
                )
                Spacer(Modifier.padding(top = 6.dp))
                OutlinedTextField(
                    value = customText,
                    onValueChange = { customText = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(
                            request.placeholder ?: stringResource(R.string.chat_ask_user_placeholder),
                            fontSize = 12.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, color = colors.textPrimary),
                    shape = RoundedCornerShape(10.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.brand,
                        unfocusedBorderColor = colors.border,
                        focusedContainerColor = colors.card,
                        unfocusedContainerColor = colors.card,
                    ),
                    minLines = 2,
                    maxLines = 4,
                )
                Spacer(Modifier.padding(top = 10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = { onAnswer(null) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.chat_ask_user_cancel), fontSize = 14.sp, color = colors.textPrimary)
                    }
                    Button(
                        onClick = { onAnswer(customText) },
                        enabled = customText.isNotBlank(),
                        modifier = Modifier.weight(1.2f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.brand,
                            contentColor = Color.White,
                            disabledContainerColor = colors.border,
                            disabledContentColor = colors.textTertiary,
                        ),
                    ) {
                        Text(stringResource(R.string.chat_ask_user_submit), fontSize = 14.sp)
                    }
                }
            } else {
                Spacer(Modifier.padding(top = 10.dp, bottom = 4.dp))
                OutlinedButton(
                    onClick = { onAnswer(null) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.chat_ask_user_cancel), fontSize = 14.sp, color = colors.textPrimary)
                }
            }
        }
    }
}
