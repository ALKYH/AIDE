package com.alky.aide

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ColumnScope.EditorPanel(doc: Document, dark: Boolean, prefs: MobilePreferences, available: Boolean,
    showSearch: Boolean, closeSearch: () -> Unit, save: () -> Unit, search: (Int, Int) -> Unit) {
    var query by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var jump by remember { mutableStateOf<SourceIssue?>(null) }
    var index by remember { mutableIntStateOf(0) }
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    if (showSearch) {
        val hits = remember(query, doc.text) { findInText(doc.name, doc.text, query, 1000) }
        val current = index.coerceAtMost((hits.size - 1).coerceAtLeast(0))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextField(query, { query = it; index = 0 }, Modifier.weight(1f), label = "查找", singleLine = true)
            TextField(replacement, { replacement = it }, Modifier.weight(1f), label = "替换为", singleLine = true)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (hits.isEmpty()) "无匹配" else "${current + 1} / ${hits.size}",
                Modifier.weight(1f), style = styles.footnote1)
            MobileIcon("search", "定位", hits.isNotEmpty()) { jump = hits[current] }
            MobileIcon("down", "下一处", hits.size > 1) { index = (current + 1) % hits.size; jump = hits[index] }
            Action("替换", hits.isNotEmpty()) {
                val hit = hits[current]
                doc.edit(replaceAt(doc.text, hit.line, hit.column, query, replacement, true))
                jump = hit
            }
            MobileIcon("close", "收起查找", click = closeSearch)
        }
    }
    val font = prefs.font
    val style = styles.body2.copy(fontFamily = FontFamily.Monospace, fontSize = font.sp,
        lineHeight = (font + 7).sp, color = colors.onSurface)
    CodePane(doc.name, doc.text, doc::edit, font, prefs.indent, dark, colors.primary, style,
        jump, { jump = null }, {}, frame = { content ->
            val shape = RoundedCornerShape(16.dp)
            Box(Modifier.weight(1f).fillMaxWidth().clip(shape)
                .background(if (dark) Color(0xff19221c) else Color(0xfff1f4ef))
                .border(1.dp, colors.onSurface.copy(.10f), shape)) { content() }
        }, gutter = { metrics, scroll, count, _ ->
            if (prefs.numbers) NumberGutter(metrics, scroll, count, font, style.copy(color = colors.onSurface.copy(.65f)))
        }) { position, selection, indent ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(position, Modifier.weight(1f), style = styles.footnote2, maxLines = 2)
            if (!selection.collapsed) MobileIcon("chat", "问助手") { search(selection.min, selection.max) }
            MobileIcon("undo", "撤销编辑", doc.history.canUndo(doc.text)) { doc.undo() }
            MobileIcon("redo", "重做编辑", doc.history.canRedo(doc.text)) { doc.redo() }
            MobileIcon("save", "保存文件", doc.dirty && available, click = save)
            MobileIcon("indent", "增加缩进", click = indent)
            Spacer(Modifier.width(52.dp))
        }
    }
}

@Composable
private fun NumberGutter(metrics: TextLayoutResult?, scroll: ScrollState, count: Int, font: Int, style: TextStyle) {
    val density = LocalDensity.current
    val numbers = remember(metrics) {
        val text = metrics?.layoutInput?.text?.text.orEmpty()
        var line = 0
        IntArray(metrics?.lineCount ?: 0) {
            val start = requireNotNull(metrics).getLineStart(it)
            if (start == 0 || text.getOrNull(start - 1) == '\n') ++line else 0
        }
    }
    val measurer = rememberTextMeasurer(cacheSize = 64)
    Canvas(Modifier.width(with(density) { (font * count.toString().length * .7f).sp.toDp() } + 10.dp)
        .height(with(density) { (metrics?.size?.height ?: 0).toDp() })) {
        if (metrics == null || numbers.isEmpty()) return@Canvas
        val first = metrics.getLineForVerticalPosition(scroll.value.toFloat())
        val last = metrics.getLineForVerticalPosition((scroll.value + scroll.viewportSize).toFloat())
        for (line in first..last) if (numbers[line] > 0) {
            val label = measurer.measure(numbers[line].toString(), style)
            drawText(label, topLeft = Offset(0f, metrics.getLineBaseline(line) - label.firstBaseline))
        }
    }
}
