package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.theme.JetbrainsMono
import me.rerere.rikkahub.utils.toDp

/**
 * 收敛 `Markdown.kt`（原生 AST 路径）与 `MarkdownNew.kt`（Jsoup DOM 路径）共用的渲染原子，
 * 确保两条管线在引用胶囊、可视化围栏槽位、引用块边框、任务复选框、块级与单体行内公式上保持一致。
 */
internal fun AnnotatedString.Builder.appendCitationCapsule(
    domain: String,
    id: String,
    inlineContents: MutableMap<String, InlineTextContent>,
    colorScheme: ColorScheme,
    onClickCitation: (String) -> Unit,
) {
    if (id.length != 6) return
    val inlineKey = "citation:$id"
    inlineContents.putIfAbsent(
        inlineKey,
        InlineTextContent(
            placeholder = Placeholder(
                width = (domain.length * 7).sp,
                height = 1.em,
                placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
            ),
            children = {
                Box(
                    modifier = Modifier
                        .clickable { onClickCitation(id.trim()) }
                        .fillMaxSize()
                        .clip(CircleShape)
                        .background(colorScheme.tertiaryContainer.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = domain,
                        modifier = Modifier.wrapContentSize(),
                        style = TextStyle(
                            fontSize = 10.sp,
                            lineHeight = 10.sp,
                            fontFamily = JetbrainsMono,
                            color = colorScheme.onTertiaryContainer,
                            fontWeight = FontWeight.Thin,
                        ),
                    )
                }
            },
        ),
    )
    appendInlineContent(inlineKey)
}

@Composable
internal fun renderVisualizationFenceSlot(slot: String?): Boolean {
    if (slot == null) return false
    LocalOverflowVizFences.current[slot]?.let {
        VisualizationQuotaNotice(it)
        return true
    }
    val fence = LocalPreparedVizFences.current[slot]
    val renderer = LocalVizFenceRenderer.current
    if (fence != null && renderer != null) {
        key(fence.ordinal) { renderer(fence) }
        return true
    }
    return false
}

@Composable
internal fun MarkdownBlockQuote(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    ProvideTextStyle(LocalTextStyle.current.copy(fontStyle = FontStyle.Italic)) {
        val borderColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
        val bgColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f)
        Column(
            modifier = modifier
                .drawWithContent {
                    drawContent()
                    drawRect(color = bgColor, size = size)
                    drawRect(color = borderColor, size = Size(10f, size.height))
                }
                .padding(8.dp),
            content = content,
        )
    }
}

@Composable
internal fun MarkdownTaskCheckbox(
    checked: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(2.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .padding(2.dp)
                .size(LocalTextStyle.current.fontSize.toDp() * 0.8f),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(
                    imageVector = HugeIcons.Tick01,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
internal fun MarkdownMathBlock(
    formula: String,
    modifier: Modifier = Modifier,
) {
    val enableLatexRendering = LocalSettings.current.displaySetting.enableLatexRendering
    if (enableLatexRendering) {
        MathBlock(
            latex = formula,
            modifier = modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            fontSize = LocalTextStyle.current.fontSize,
        )
    } else {
        Text(
            text = formula,
            fontFamily = FontFamily.Monospace,
            modifier = modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
        )
    }
}

internal fun AnnotatedString.Builder.appendSingleInlineLatex(
    formula: String,
    fontSizePx: Float,
    colorArgb: Int,
    backgroundArgb: Int,
    density: Density,
    inlineContents: MutableMap<String, InlineTextContent>,
) {
    if (inlineContents.containsKey(formula)) {
        appendInlineContent(formula, "[Latex]")
        return
    }
    val drawable = getLatexDrawable(
        latex = formula,
        fontSize = fontSizePx,
        color = colorArgb,
        background = backgroundArgb,
    )
    if (drawable != null) {
        appendInlineContent(formula, "[Latex]")
        val (width, height) = with(density) {
            drawable.bounds.width().toSp() to drawable.bounds.height().toSp()
        }
        inlineContents[formula] = InlineTextContent(
            placeholder = Placeholder(
                width = width,
                height = height,
                placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
            ),
            children = {
                LatexDrawable(drawable = drawable)
            },
        )
    } else {
        withStyle(SpanStyle(fontFamily = FontFamily.Monospace, fontSize = 0.95.em)) {
            append(formula)
        }
    }
}
