package seeyuer.sayin.ui

import android.icu.text.BreakIterator
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import seeyuer.sayin.designsystem.VoiceLinkTheme
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale

class JustificationPreviewActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { VoiceLinkTheme { JustificationPreview() } }
    }
}

private val samples = listOf(
    "明天下午在 B 区开会，请带上 SayIn 的使用说明和 Android 测试记录。我们先看 24.5 ms 的录音延迟，再核对识别结果。\n现场确认后再发布。",
    "会议时间改到明天下午三点，请带上打印好的资料。负责人提醒大家：「先核对草稿，再确认发送。」\n南门集合。",
    "下一版先检查「本地识别」和「云端识别」，测试 SayIn Beta、Wi-Fi 6 与 24.5 ms 的结果。\n记录：example.com/sayin-preview。",
)

@Composable
private fun JustificationPreview() {
    var sampleIndex by rememberSaveable { mutableIntStateOf(0) }
    var compress by rememberSaveable { mutableStateOf(true) }
    val sample = samples[sampleIndex]
    val colors = MiuixTheme.colorScheme
    val style = draftTextStyle(false, DraftTextSettings())
    Column(
        Modifier.fillMaxSize().background(colors.background)
            .verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("中英文两端对齐", style = MiuixTheme.textStyles.title3)
        TabRowWithContour(
            tabs = listOf("中英混排", "纯中文", "标点与链接"),
            selectedTabIndex = sampleIndex,
            onTabSelected = { sampleIndex = it },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("压缩中文标点")
            Switch(checked = compress, onCheckedChange = { compress = it })
        }
        Text("现有 · 词间对齐", fontSize = 13.sp, color = colors.onSurfaceSecondary)
        Card(Modifier.fillMaxWidth()) {
            Text(sample, Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                style = style.copy(textAlign = TextAlign.Justify))
        }
        Text("试验 · 字间与词间对齐", fontSize = 13.sp, color = colors.onSurfaceSecondary)
        Card(Modifier.fillMaxWidth()) {
            MixedTextPreview(sample, style, compress)
        }
    }
}

@Composable
private fun MixedTextPreview(sample: String, style: TextStyle, compress: Boolean) {
    val measurer = rememberTextMeasurer(cacheSize = 96)
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
        val width = constraints.maxWidth
        val em = with(density) { style.fontSize.toPx() }
        val layout = remember(sample, style, width, measurer) {
            measurer.measure(sample, style, constraints = Constraints.fixedWidth(width))
        }
        val runs = remember(layout, compress, em, measurer) {
            arrangeRuns(layout, measurer, style, width, em, compress)
        }
        Canvas(
            Modifier.fillMaxWidth().height(with(density) { layout.size.height.toDp() })
                .semantics { text = AnnotatedString(sample) },
        ) {
            for (run in runs) drawText(run.layout, topLeft = run.origin)
        }
    }
}

private data class PositionedRun(val layout: TextLayoutResult, val origin: Offset)

private fun arrangeRuns(
    layout: TextLayoutResult,
    measurer: TextMeasurer,
    style: TextStyle,
    width: Int,
    em: Float,
    compress: Boolean,
): List<PositionedRun> = buildList {
    val sample = layout.layoutInput.text.text
    for (index in 0 until layout.lineCount) {
        val start = layout.getLineStart(index)
        val end = layout.getLineEnd(index, visibleEnd = true)
        if (end <= start) continue
        val line = sample.substring(start, end)
        val lineEnd = layout.getLineEnd(index)
        val paragraphEnd = lineEnd == sample.length || sample.getOrNull(lineEnd - 1) == '\n'
        val wholeLine = measurer.measure(line, style, softWrap = false)
        val baseline = layout.getLineBaseline(index)
        if (paragraphEnd) {
            add(PositionedRun(wholeLine, Offset(0f, baseline - wholeLine.firstBaseline)))
            continue
        }

        val adjustments = mixedBoundaries(line, em, compress)
        if (adjustments.isEmpty()) {
            add(PositionedRun(wholeLine, Offset(0f, baseline - wholeLine.firstBaseline)))
            continue
        }
        val positions = listOf(0) + adjustments.map { it.offset } + line.length
        val measured = positions.zipWithNext().map { (from, to) ->
            val segment = line.substring(from, to)
            // Make a boundary space internal to its measured run so its width is counted.
            val measuredText = if (segment.endsWith(' ')) segment + '\u2060' else segment
            measurer.measure(measuredText, style, softWrap = false)
        }
        val widths = measured.map { it.getLineRight(0) }
        val naturalWidth = widths.sum() + adjustments.sumOf { it.compression.toDouble() }.toFloat()
        if (naturalWidth > width) {
            add(PositionedRun(wholeLine, Offset(0f, baseline - wholeLine.firstBaseline)))
            continue
        }
        val stretchCount = adjustments.count { it.stretch }
        val gap = if (stretchCount == 0) 0f else ((width - naturalWidth) / stretchCount).coerceIn(0f, em * 0.28f)
        var x = 0f
        for ((runIndex, run) in measured.withIndex()) {
            add(PositionedRun(run, Offset(x, baseline - run.firstBaseline)))
            x += widths[runIndex]
            adjustments.getOrNull(runIndex)?.let { x += it.compression + if (it.stretch) gap else 0f }
        }
    }
}

private data class Boundary(val offset: Int, val stretch: Boolean, val compression: Float)
private val closingPunctuation = "，。！？；：、）》】」』".map(Char::code).toSet()
private val openingPunctuation = "（《【「『".map(Char::code).toSet()

private fun mixedBoundaries(line: String, em: Float, compress: Boolean): List<Boundary> = buildList {
    val graphemes = BreakIterator.getCharacterInstance(Locale.ROOT)
    graphemes.setText(line)
    var left = graphemes.first()
    var middle = graphemes.next()
    while (middle != BreakIterator.DONE && middle < line.length) {
        val before = line.codePointAt(left)
        val after = line.codePointAt(middle)
        val leadingHan = isHan(before)
        val trailingHan = isHan(after)
        val stretch = before == ' '.code ||
            (leadingHan && (trailingHan || Character.isLetterOrDigit(after))) ||
            (trailingHan && Character.isLetterOrDigit(before))
        val squeeze = compress && (before in closingPunctuation || after in openingPunctuation)
        if (stretch || squeeze) add(Boundary(middle, stretch, if (squeeze) -em * 0.18f else 0f))
        left = middle
        middle = graphemes.next()
    }
}
