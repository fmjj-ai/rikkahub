package me.rerere.rikkahub.ui.components.richtext

import android.graphics.Rect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import ru.noties.jlatexmath.JLatexMathDrawable
import ru.noties.jlatexmath.JLatexMathSplitter

private const val MAX_LATEX_CACHE_ENTRIES = 256

private data class LatexDrawableCacheKey(
    val latex: String,
    val fontSizeBits: Int,
    val color: Int,
    val background: Int,
)

private data class SplitLatexCacheKey(
    val latex: String,
    val maxWidthBits: Int,
    val fontSizeBits: Int,
    val color: Int,
)

private val latexDrawableCache = object : LinkedHashMap<LatexDrawableCacheKey, JLatexMathDrawable>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LatexDrawableCacheKey, JLatexMathDrawable>?): Boolean =
        size > MAX_LATEX_CACHE_ENTRIES
}

private val splitLatexCache = object : LinkedHashMap<SplitLatexCacheKey, List<JLatexMathDrawable>>(64, 0.75f, true) {
    override fun removeEldestEntry(
        eldest: MutableMap.MutableEntry<SplitLatexCacheKey, List<JLatexMathDrawable>>?,
    ): Boolean = size > MAX_LATEX_CACHE_ENTRIES
}

fun assumeLatexSize(latex: String, fontSize: Float): Rect {
    return getLatexDrawable(latex = latex, fontSize = fontSize, color = 0, background = 0)?.bounds ?: Rect(0, 0, 0, 0)
}

@Composable
fun LatexText(
    latex: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = TextUnit.Unspecified,
    color: Color = Color.Unspecified,
    style: TextStyle = LocalTextStyle.current
) {
    val mergedStyle = style.merge(
        fontSize = fontSize,
        color = color
    )
    val density = LocalDensity.current

    val drawable = remember(latex, density, mergedStyle) {
        with(density) {
            getLatexDrawable(
                latex = latex,
                fontSize = mergedStyle.fontSize.toPx(),
                color = mergedStyle.color.toArgb(),
                background = mergedStyle.background.toArgb()
            )
        }
    }

    if (drawable != null) {
        LatexDrawable(
            drawable = drawable,
            modifier = modifier
        )
    } else {
        Text(
            text = latex,
            style = mergedStyle,
            modifier = modifier
        )
    }
}

fun getLatexDrawable(
    latex: String,
    fontSize: Float,
    color: Int,
    background: Int
): JLatexMathDrawable? {
    val processed = processLatex(latex)
    val key = LatexDrawableCacheKey(processed, fontSize.toRawBits(), color, background)
    synchronized(latexDrawableCache) {
        latexDrawableCache[key]?.let { return it }
    }
    return runCatching {
        JLatexMathDrawable.builder(processed)
            .textSize(fontSize)
            .color(color)
            .background(background)
            .padding(0)
            .align(JLatexMathDrawable.ALIGN_LEFT)
            .build()
    }.onSuccess { drawable ->
        synchronized(latexDrawableCache) {
            latexDrawableCache[key] = drawable
        }
    }.onFailure {
        it.printStackTrace()
    }.getOrNull()
}

/**
 * 将一条行内公式按顶层运算符水平拆分为多段 Drawable，
 * 以便在文本流中换行，避免单体公式过长被挤出屏幕。
 * 拆分失败时返回空列表，调用方需自行回退。
 */
fun splitLatex(
    latex: String,
    maxWidthPx: Float,
    fontSize: Float,
    color: Int
): List<JLatexMathDrawable> {
    val processed = processLatex(latex)
    val key = SplitLatexCacheKey(processed, maxWidthPx.toRawBits(), fontSize.toRawBits(), color)
    synchronized(splitLatexCache) {
        splitLatexCache[key]?.let { return it }
    }
    return runCatching {
        JLatexMathSplitter.split(processed, maxWidthPx, fontSize, color)
    }.onSuccess { drawables ->
        synchronized(splitLatexCache) {
            splitLatexCache[key] = drawables
        }
    }.onFailure {
        it.printStackTrace()
    }.getOrElse { emptyList() }
}

@Composable
fun LatexDrawable(
    drawable: JLatexMathDrawable,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    with(density) {
        Canvas(
            modifier = modifier.size(
                width = drawable.bounds.width().toDp(),
                height = drawable.bounds.height().toDp()
            )
        ) {
            drawable.draw(drawContext.canvas.nativeCanvas)
        }
    }
}

private val latexDelimiterRegex = Regex(
    """\$\$(.*)\$\$|\$(.*)\$|\\\[(.*)\\\]|\\\((.*)\\\)""",
    RegexOption.DOT_MATCHES_ALL,
)

private fun processLatex(latex: String): String {
    val trimmed = latex.trim()
    if (trimmed.length < 2 || (trimmed[0] != '$' && trimmed[0] != '\\')) return trimmed
    val match = latexDelimiterRegex.matchEntire(trimmed) ?: return trimmed
    for (groupIndex in 1..4) {
        val group = match.groups[groupIndex]
        if (group != null) return group.value.trim()
    }
    return trimmed
}
