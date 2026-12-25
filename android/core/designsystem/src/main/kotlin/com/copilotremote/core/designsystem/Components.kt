package com.copilotremote.core.designsystem

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.copilotremote.core.model.PendingElicitation
import com.copilotremote.core.model.PendingPermission
import com.copilotremote.core.model.ToolCallItem

@Composable
fun SelectorPill(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = CopilotColors.TextSecondary,
    trailingChevron: Boolean = true,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = CopilotColors.PillSurface,
        border = BorderStroke(1.dp, CopilotColors.BorderSubtle),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = label,
                color = CopilotColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 148.dp),
            )
            if (trailingChevron) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = CopilotColors.TextMuted,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
fun StatusDot(
    color: Color,
    pulsing: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val alpha = if (pulsing) {
        val inf = rememberInfiniteTransition(label = "pulse")
        val a by inf.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(750), RepeatMode.Reverse),
            label = "dotAlpha",
        )
        a
    } else {
        1f
    }
    Box(
        modifier = modifier
            .size(8.dp)
            .alpha(alpha)
            .clip(CircleShape)
            .background(color),
    )
}

@Composable
fun ToolCallCard(
    item: ToolCallItem,
    modifier: Modifier = Modifier,
) {
    var expanded by remember(item.id) { mutableStateOf(false) }
    val statusColor = when (item.status.lowercase()) {
        "completed", "done" -> CopilotColors.AccentMint
        "failed", "error" -> CopilotColors.AccentRed
        else -> CopilotColors.AccentAmber
    }
    val statusIcon = when (item.status.lowercase()) {
        "completed", "done" -> Icons.Rounded.CheckCircle
        "failed", "error" -> Icons.Rounded.ErrorOutline
        else -> Icons.Rounded.Terminal
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = CopilotColors.CardSurface,
        border = BorderStroke(1.dp, CopilotColors.BorderSubtle),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = statusIcon,
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = item.title,
                    color = CopilotColors.TextPrimary,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = CopilotColors.TextMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CopilotColors.CodeBg)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!item.input.isNullOrBlank()) {
                        Text(stringResource(R.string.tool_input_label), color = CopilotColors.TextMuted, fontSize = 11.sp)
                        SelectionContainer {
                            Text(
                                text = item.input!!,
                                color = CopilotColors.AccentBlue,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                    if (!item.output.isNullOrBlank()) {
                        Text(stringResource(R.string.tool_output_label), color = CopilotColors.TextMuted, fontSize = 11.sp)
                        SelectionContainer {
                            Text(
                                text = item.output!!,
                                color = CopilotColors.TextSecondary,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PermissionDialogCard(
    request: PendingPermission,
    onDecision: (optionId: String?, approved: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF171C28),
        border = BorderStroke(1.dp, CopilotColors.AccentAmber.copy(alpha = 0.7f)),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = CopilotColors.AccentAmber,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = if (request.readOnly) {
                        stringResource(R.string.perm_read_only_title)
                    } else {
                        stringResource(R.string.perm_approval_title)
                    },
                    color = CopilotColors.AccentAmber,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(text = request.title, color = CopilotColors.TextPrimary, fontSize = 14.sp)
            if (!request.command.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = CopilotColors.CodeBg,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = request.command!!,
                        color = CopilotColors.AccentMint,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { onDecision(null, false) },
                    modifier = Modifier.weight(1f),
                    border = BorderStroke(1.dp, CopilotColors.AccentRed.copy(alpha = 0.6f)),
                ) {
                    Text(stringResource(R.string.perm_deny), color = CopilotColors.AccentRed)
                }
                val allowOpt = request.options.firstOrNull { it.kind.contains("allow") }
                    ?: request.options.firstOrNull()
                Button(
                    onClick = { onDecision(allowOpt?.optionId, true) },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CopilotColors.ComposerGlowGreen,
                        contentColor = Color.White,
                    ),
                ) {
                    Text(allowOpt?.name ?: stringResource(R.string.perm_allow))
                }
            }
        }
    }
}

@Composable
fun ElicitationFormCard(
    request: PendingElicitation,
    onRespond: (action: String, answer: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var answer by remember(request.requestId) { mutableStateOf("") }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = CopilotColors.CardSurface,
        border = BorderStroke(1.dp, CopilotColors.AccentBlue.copy(alpha = 0.65f)),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.elicitation_title),
                color = CopilotColors.AccentBlue,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(text = request.message, color = CopilotColors.TextPrimary, fontSize = 14.sp)
            OutlinedTextField(
                value = answer,
                onValueChange = { answer = it },
                placeholder = { Text(stringResource(R.string.elicitation_placeholder)) },
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = CopilotColors.AccentBlue,
                    unfocusedBorderColor = CopilotColors.BorderSubtle,
                    focusedTextColor = CopilotColors.TextPrimary,
                    unfocusedTextColor = CopilotColors.TextPrimary,
                ),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onRespond("decline", null) },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.elicitation_skip), color = CopilotColors.TextSecondary)
                }
                Button(
                    onClick = { onRespond("accept", answer) },
                    enabled = answer.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.elicitation_submit))
                }
            }
        }
    }
}

private sealed interface MdBlock {
    data class TextBlock(val text: String) : MdBlock
    data class CodeBlock(val lang: String, val code: String) : MdBlock
}

@Composable
fun MarkdownText(
    content: String,
    color: Color = CopilotColors.TextPrimary,
    modifier: Modifier = Modifier,
) {
    val blocks = remember(content) { parseMarkdownBlocks(content) }
    val clipboard = LocalClipboardManager.current

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.CodeBlock -> {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = CopilotColors.CodeBg,
                        border = BorderStroke(1.dp, CopilotColors.BorderSubtle),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFF141A26))
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = block.lang.ifBlank { "code" },
                                    color = CopilotColors.TextMuted,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                                IconButton(
                                    onClick = { clipboard.setText(AnnotatedString(block.code)) },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ContentCopy,
                                        contentDescription = stringResource(R.string.code_copy),
                                        tint = CopilotColors.TextSecondary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                            SelectionContainer {
                                Text(
                                    text = block.code,
                                    color = Color(0xFFD6E4FF),
                                    fontSize = 12.5.sp,
                                    lineHeight = 18.sp,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                    }
                }
                is MdBlock.TextBlock -> {
                    val annotated = remember(block.text, color) { formatInlineMarkdown(block.text, color) }
                    SelectionContainer {
                        Text(
                            text = annotated,
                            fontSize = 14.5.sp,
                            lineHeight = 21.sp,
                        )
                    }
                }
            }
        }
    }
}

private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val lines = raw.lines()
    val result = mutableListOf<MdBlock>()
    val textBuf = StringBuilder()
    val codeBuf = StringBuilder()
    var inCode = false
    var codeLang = ""

    for (line in lines) {
        if (line.trimStart().startsWith("```")) {
            if (inCode) {
                result.add(MdBlock.CodeBlock(codeLang, codeBuf.toString().trimEnd()))
                codeBuf.clear()
                inCode = false
                codeLang = ""
            } else {
                if (textBuf.isNotEmpty()) {
                    result.add(MdBlock.TextBlock(textBuf.toString().trimEnd()))
                    textBuf.clear()
                }
                inCode = true
                codeLang = line.trimStart().removePrefix("```").trim()
            }
        } else if (inCode) {
            codeBuf.appendLine(line)
        } else {
            textBuf.appendLine(line)
        }
    }
    if (inCode && codeBuf.isNotEmpty()) {
        result.add(MdBlock.CodeBlock(codeLang, codeBuf.toString().trimEnd()))
    } else if (textBuf.isNotEmpty()) {
        result.add(MdBlock.TextBlock(textBuf.toString().trimEnd()))
    }
    return result
}

private fun formatInlineMarkdown(text: String, baseColor: Color) = buildAnnotatedString {
    val lines = text.lines()
    lines.forEachIndexed { idx, line ->
        val trimmed = line.trimStart()
        val isHeading = trimmed.startsWith("#")
        val contentLine = when {
            trimmed.startsWith("### ") -> trimmed.removePrefix("### ")
            trimmed.startsWith("## ") -> trimmed.removePrefix("## ")
            trimmed.startsWith("# ") -> trimmed.removePrefix("# ")
            trimmed.startsWith("- ") -> "• " + trimmed.removePrefix("- ")
            trimmed.startsWith("* ") -> "• " + trimmed.removePrefix("* ")
            else -> line
        }

        var i = 0
        while (i < contentLine.length) {
            if (contentLine[i] == '`') {
                val end = contentLine.indexOf('`', i + 1)
                if (end > i) {
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = Color(0xFF1F2937),
                            color = CopilotColors.AccentMint,
                            fontSize = 13.sp,
                        ),
                    ) {
                        append(contentLine.substring(i + 1, end))
                    }
                    i = end + 1
                    continue
                }
            }
            if (i + 1 < contentLine.length && contentLine[i] == '*' && contentLine[i + 1] == '*') {
                val end = contentLine.indexOf("**", i + 2)
                if (end > i + 1) {
                    withStyle(
                        SpanStyle(
                            fontWeight = FontWeight.SemiBold,
                            color = CopilotColors.TextPrimary,
                        ),
                    ) {
                        append(contentLine.substring(i + 2, end))
                    }
                    i = end + 2
                    continue
                }
            }
            withStyle(
                SpanStyle(
                    color = if (isHeading) CopilotColors.TextPrimary else baseColor,
                    fontWeight = if (isHeading) FontWeight.SemiBold else FontWeight.Normal,
                    fontSize = if (isHeading) 15.5.sp else 14.5.sp,
                ),
            ) {
                append(contentLine[i])
            }
            i++
        }
        if (idx < lines.lastIndex) append('\n')
    }
}
