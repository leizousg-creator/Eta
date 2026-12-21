package io.github.mangi.eta.ui.components.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.question.FormattedUserQuestionReply
import io.github.mangi.eta.agent.question.UserQuestionAnswerDraft
import io.github.mangi.eta.agent.question.UserQuestionPromptSpec
import io.github.mangi.eta.agent.question.formatUserQuestionAnswers
import io.github.mangi.eta.agent.question.optionLetterForIndex
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 消息流内联的方案选择卡（ask_user_question）：
 * - 未提交时展示单选 / 多选方案、推荐标记与「其他（自定义填写）」输入框；
 * - 已提交或已有后续用户消息后折叠为摘要，避免误重复提交；
 * - 提交后通过聊天发送入口把选择作为普通用户消息发回给模型。
 */
@Composable
internal fun UserQuestionMessageCard(
    message: ToolActivityMessageUi,
    answered: Boolean,
    enabled: Boolean,
    onSubmit: ((UserQuestionPromptSpec, FormattedUserQuestionReply) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val spec = remember(message.command) { UserQuestionPromptSpec.decode(message.command) }
    if (spec == null) {
        ToolActivityInline(
            message = message,
            onOpenBrowser = {},
            showBrowserShortcut = false,
            modifier = modifier,
        )
        return
    }
    val locked = answered || !enabled || onSubmit == null
    val drafts = remember(spec.promptId) { mutableStateMapOf<String, UserQuestionAnswerDraft>() }
    val palette = MiuixTheme.colorScheme
    Column(
        modifier = modifier
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .fillMaxWidth()
            .background(palette.surfaceContainerHigh, RoundedCornerShape(16.dp))
            .border(0.5.dp, palette.outline.copy(alpha = 0.25f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = spec.title.ifBlank { stringResource(R.string.question_card_default_title) },
            style = MiuixTheme.textStyles.title4,
            fontWeight = FontWeight.SemiBold,
            color = palette.onSurface,
        )
        if (answered) {
            Text(
                text = stringResource(R.string.question_card_submitted),
                style = MiuixTheme.textStyles.footnote2,
                color = palette.onSurfaceVariantSummary,
            )
        }
        spec.questions.forEach { question ->
            val draft = drafts[question.id] ?: UserQuestionAnswerDraft()
            if (spec.questions.size > 1) {
                Text(
                    text = question.question,
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.Medium,
                    color = palette.onSurface,
                )
            } else if (question.question != spec.title) {
                Text(
                    text = question.question,
                    style = MiuixTheme.textStyles.body2,
                    color = palette.onSurface,
                )
            }
            question.options.forEachIndexed { index, option ->
                val selected = index in draft.selectedIndices
                QuestionOptionRow(
                    letter = optionLetterForIndex(index),
                    label = option.label,
                    description = option.description,
                    recommended = option.recommended,
                    selected = selected,
                    multiSelect = question.multiSelect,
                    locked = locked,
                    onClick = {
                        val nextSelected = when {
                            question.multiSelect -> if (selected) draft.selectedIndices - index else draft.selectedIndices + index
                            selected -> emptySet()
                            else -> setOf(index)
                        }
                        drafts[question.id] = draft.copy(selectedIndices = nextSelected, otherSelected = false)
                    },
                )
            }
            if (!locked) {
                QuestionOptionRow(
                    letter = optionLetterForIndex(question.options.size),
                    label = stringResource(R.string.question_card_other),
                    description = "",
                    recommended = false,
                    selected = draft.otherSelected,
                    multiSelect = false,
                    locked = false,
                    onClick = {
                        drafts[question.id] = if (question.multiSelect) {
                            draft.copy(otherSelected = !draft.otherSelected)
                        } else {
                            draft.copy(selectedIndices = emptySet(), otherSelected = true)
                        }
                    },
                )
                if (draft.otherSelected) {
                    val textColor = palette.onSurface
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(palette.surface, RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        if (draft.otherText.isEmpty()) {
                            Text(
                                text = stringResource(R.string.question_card_custom_hint),
                                style = MiuixTheme.textStyles.body2,
                                color = palette.onSurfaceVariantSummary,
                            )
                        }
                        BasicTextField(
                            value = draft.otherText,
                            onValueChange = { text ->
                                drafts[question.id] = draft.copy(otherSelected = true, otherText = text)
                            },
                            textStyle = MiuixTheme.textStyles.body2.copy(color = textColor, fontSize = 14.sp),
                            cursorBrush = SolidColor(palette.primary),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
        if (!locked) {
            val allComplete = spec.questions.all { q -> drafts[q.id]?.isComplete() == true }
            val submitBg = if (allComplete) palette.primary else palette.surfaceContainerHighest
            val submitFg = if (allComplete) palette.onPrimary else palette.onSurfaceVariantSummary
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(submitBg, RoundedCornerShape(12.dp))
                    .clickable(enabled = allComplete) {
                        val reply = formatUserQuestionAnswers(spec, drafts.toMap())
                        onSubmit?.invoke(spec, reply)
                    }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.question_card_submit),
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.SemiBold,
                    color = submitFg,
                )
            }
        }
    }
}

@Composable
private fun QuestionOptionRow(
    letter: String,
    label: String,
    description: String,
    recommended: Boolean,
    selected: Boolean,
    multiSelect: Boolean,
    locked: Boolean,
    onClick: () -> Unit,
) {
    val palette = MiuixTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (selected) palette.primary.copy(alpha = 0.10f) else Color.Transparent,
                shape,
            )
            .border(
                0.6.dp,
                if (selected) palette.primary.copy(alpha = 0.65f) else palette.outline.copy(alpha = 0.25f),
                shape,
            )
            .clickable(enabled = !locked, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 2.dp)
                .size(18.dp)
                .background(
                    if (selected) palette.primary else Color.Transparent,
                    if (multiSelect) RoundedCornerShape(4.dp) else CircleShape,
                )
                .border(
                    1.dp,
                    if (selected) palette.primary else palette.outline.copy(alpha = 0.55f),
                    if (multiSelect) RoundedCornerShape(4.dp) else CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Text(
                    text = "✓",
                    color = palette.onPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "$letter. $label",
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = palette.onSurface,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (recommended) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.question_card_recommended),
                        style = MiuixTheme.textStyles.footnote2,
                        color = palette.primary,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            if (description.isNotBlank()) {
                Text(
                    text = description,
                    style = MiuixTheme.textStyles.footnote2,
                    color = palette.onSurfaceVariantSummary,
                )
            }
        }
    }
}
