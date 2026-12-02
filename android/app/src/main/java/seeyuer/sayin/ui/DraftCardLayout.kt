package seeyuer.sayin.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val DraftCardMaxWidth = 640.dp
internal val DraftCardMargin = 20.dp
internal val DraftCardStartInset = 16.dp
internal val DraftCardEndInset = 12.dp
internal val DraftCardCornerRadius = 28.dp
internal val DraftToolWidth = 48.dp

@Composable
internal fun DraftToolRows(
    tools: List<DraftTool>,
    side: DraftToolSide,
    availableWidth: Dp,
    modifier: Modifier = Modifier,
    content: @Composable (DraftTool) -> Unit,
) {
    if (tools.isEmpty()) return
    val capacity = (availableWidth / DraftToolWidth).toInt().coerceAtLeast(1)
    val lineCount = (tools.size + capacity - 1) / capacity
    val perLine = (tools.size + lineCount - 1) / lineCount
    val rows = tools.chunked(perLine)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (row in rows) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = when {
                    row.size < perLine -> Arrangement.SpaceEvenly
                    lineCount > 1 || row.size > DRAFT_TOOL_SIDE_CHOICE_MAX -> Arrangement.SpaceBetween
                    side == DraftToolSide.End -> Arrangement.spacedBy(4.dp, Alignment.End)
                    else -> Arrangement.spacedBy(4.dp, Alignment.Start)
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                row.forEach { content(it) }
            }
        }
    }
}
