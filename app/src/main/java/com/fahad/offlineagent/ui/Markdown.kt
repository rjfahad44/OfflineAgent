package com.fahad.offlineagent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Offline markdown renderer tuned for chat replies: headings, bullet and
 * numbered lists, fenced code, block quotes, rules, plus inline bold / italic /
 * code / links. No third-party dependency, unknown syntax degrades to text.
 */
@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { parseBlocks(text) }
    val colors = MaterialTheme.colorScheme
    val codeBg = colors.surfaceContainerHighest

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        blocks.forEach { block ->
            when (block) {
                is Block.Heading -> Text(
                    text = inline(block.text, codeBg, colors.onSurface),
                    style = when (block.level) {
                        1 -> MaterialTheme.typography.titleMedium
                        2 -> MaterialTheme.typography.titleSmall
                        else -> MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
                    },
                    modifier = Modifier.padding(top = if (block.level == 1) 4.dp else 2.dp),
                )

                is Block.Bullet -> Row(Modifier.fillMaxWidth()) {
                    Text(
                        "•",
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 2.dp, end = 9.dp).width(8.dp),
                    )
                    Text(inline(block.text, codeBg, colors.onSurface), modifier = Modifier.weight(1f))
                }

                is Block.Numbered -> Row(Modifier.fillMaxWidth()) {
                    Text(
                        "${block.index}.",
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(start = 1.dp, end = 8.dp).width(22.dp),
                    )
                    Text(inline(block.text, codeBg, colors.onSurface), modifier = Modifier.weight(1f))
                }

                is Block.Quote -> Row(Modifier.fillMaxWidth()) {
                    Box(
                        Modifier
                            .width(2.dp)
                            .height(20.dp)
                            .background(colors.outline, RoundedCornerShape(1.dp))
                    )
                    Text(
                        inline(block.text, codeBg, colors.onSurfaceVariant),
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }

                is Block.Rule -> HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = colors.outlineVariant,
                    thickness = 0.7.dp,
                )

                is Block.Code -> Surface(
                    color = codeBg,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = block.text,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.5.sp,
                        lineHeight = 19.sp,
                        color = colors.onSurface,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }

                is Block.Paragraph -> Text(inline(block.text, codeBg, colors.onSurface))
            }
        }
    }
}

private sealed interface Block {
    data class Heading(val level: Int, val text: String) : Block
    data class Bullet(val text: String) : Block
    data class Numbered(val index: Int, val text: String) : Block
    data class Quote(val text: String) : Block
    data object Rule : Block
    data class Code(val text: String) : Block
    data class Paragraph(val text: String) : Block
}

private val headingRe = Regex("^(#{1,4})\\s+(.*)$")
private val bulletRe = Regex("^[-*•]\\s+(.*)$")
private val numberedRe = Regex("^(\\d{1,2})[.)]\\s+(.*)$")
private val ruleRe = Regex("^([-*_])\\1{2,}$")

private fun parseBlocks(input: String): List<Block> {
    val out = mutableListOf<Block>()
    val para = StringBuilder()
    val code = StringBuilder()
    var inCode = false

    fun flush() {
        if (para.isNotBlank()) {
            out += Block.Paragraph(para.toString().trim())
            para.clear()
        }
    }

    for (raw in input.lines()) {
        val line = raw.trimEnd()
        val trimmed = line.trim()

        if (trimmed.startsWith("```")) {
            flush()
            if (inCode) {
                out += Block.Code(code.toString().trimEnd())
                code.clear()
                inCode = false
            } else {
                inCode = true
            }
            continue
        }
        if (inCode) {
            code.appendLine(raw)
            continue
        }
        if (trimmed.isEmpty()) {
            flush()
            continue
        }
        if (ruleRe.matches(trimmed)) {
            flush()
            out += Block.Rule
            continue
        }
        val heading = headingRe.matchEntire(trimmed)
        if (heading != null) {
            flush()
            out += Block.Heading(heading.groupValues[1].length, heading.groupValues[2].trim())
            continue
        }
        if (trimmed.startsWith("> ")) {
            flush()
            out += Block.Quote(trimmed.removePrefix("> ").trim())
            continue
        }
        val bullet = bulletRe.matchEntire(trimmed)
        if (bullet != null) {
            flush()
            out += Block.Bullet(bullet.groupValues[1].trim())
            continue
        }
        val numbered = numberedRe.matchEntire(trimmed)
        if (numbered != null) {
            flush()
            out += Block.Numbered(numbered.groupValues[1].toInt(), numbered.groupValues[2].trim())
            continue
        }
        para.appendLine(line)
    }
    flush()
    if (inCode && code.isNotBlank()) out += Block.Code(code.toString().trimEnd())
    return out
}

/** Handles **bold**, *italic*, `code` and [label](url) -> label. */
private fun inline(source: String, codeBg: Color, codeFg: Color): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < source.length) {
        when {
            source.startsWith("**", i) -> {
                val end = source.indexOf("**", i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                        append(source.substring(i + 2, end))
                    }
                    i = end + 2
                    continue
                }
            }

            source.startsWith("`", i) -> {
                val end = source.indexOf('`', i + 1)
                if (end > i + 1) {
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = codeBg,
                            color = codeFg,
                            fontSize = 13.sp,
                        )
                    ) {
                        append(" " + source.substring(i + 1, end) + " ")
                    }
                    i = end + 1
                    continue
                }
            }

            source.startsWith("[", i) -> {
                val close = source.indexOf(']', i + 1)
                val open = if (close > 0) source.indexOf('(', close) else -1
                val end = if (open == close + 1) source.indexOf(')', open) else -1
                if (close > i && open > 0 && end > open) {
                    append(source.substring(i + 1, close))
                    i = end + 1
                    continue
                }
            }

            source.startsWith("*", i) || source.startsWith("_", i) -> {
                val marker = source[i]
                val end = source.indexOf(marker, i + 1)
                if (end > i + 1) {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(source.substring(i + 1, end))
                    }
                    i = end + 1
                    continue
                }
            }
        }
        append(source[i])
        i++
    }
}
