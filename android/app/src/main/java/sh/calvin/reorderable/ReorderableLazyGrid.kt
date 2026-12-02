package sh.calvin.reorderable

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineScope

@Composable
internal fun rememberReorderableLazyGridState(
    grid: LazyGridState,
    onMove: (from: LazyGridItemInfo, to: LazyGridItemInfo) -> Unit,
): ReorderableLazyCollectionState<LazyGridItemInfo> {
    val scope = rememberCoroutineScope()
    val move: suspend CoroutineScope.(LazyGridItemInfo, LazyGridItemInfo) -> Unit = { from, to -> onMove(from, to) }
    val onMoveState = rememberUpdatedState(move)
    val threshold = with(LocalDensity.current) { 48.dp.toPx() }
    val direction = LocalLayoutDirection.current
    val scroller = rememberScroller(grid, pixelAmountProvider = { grid.layoutInfo.viewportSize.height * ScrollAmountMultiplier })
    return remember(grid, scope, threshold, direction, scroller) {
        ReorderableLazyCollectionState(
            state = GridCollectionState(grid),
            scope = scope,
            onMoveState = onMoveState,
            scrollThreshold = threshold,
            scrollThresholdPadding = AbsolutePixelPadding.Zero,
            scroller = scroller,
            scrollMoveMode = ScrollMoveMode.INSERT,
            layoutDirection = direction,
        )
    }
}

@Composable
internal fun LazyGridItemScope.ReorderableGridItem(
    state: ReorderableLazyCollectionState<LazyGridItemInfo>,
    key: Any,
    content: @Composable ReorderableCollectionItemScope.(Boolean) -> Unit,
) {
    val dragging by state.isItemDragging(key)
    val modifier = when {
        dragging -> Modifier.zIndex(1f).graphicsLayer {
            translationX = state.draggingItemOffset.x
            translationY = state.draggingItemOffset.y
        }
        key == state.previousDraggingItemKey -> Modifier.zIndex(1f).graphicsLayer {
            translationX = state.previousDraggingItemOffset.value.x
            translationY = state.previousDraggingItemOffset.value.y
        }
        else -> Modifier.animateItem()
    }
    ReorderableCollectionItem(state, key, modifier, dragging = dragging, content = content)
}

private class GridCollectionState(private val grid: LazyGridState) : LazyCollectionState<LazyGridItemInfo> {
    override val firstVisibleItemIndex get() = grid.firstVisibleItemIndex
    override val firstVisibleItemScrollOffset get() = grid.firstVisibleItemScrollOffset
    override val layoutInfo: LazyCollectionLayoutInfo<LazyGridItemInfo>
        get() = grid.layoutInfo.let { info ->
            object : LazyCollectionLayoutInfo<LazyGridItemInfo> {
                override val viewportSize get() = info.viewportSize
                override val orientation get() = Orientation.Vertical
                override val reverseLayout get() = info.reverseLayout
                override val beforeContentPadding get() = info.beforeContentPadding
                override val visibleItemsInfo get() = info.visibleItemsInfo.map(::GridCollectionItem)
            }
        }

    override suspend fun animateScrollBy(value: Float, animationSpec: AnimationSpec<Float>) =
        grid.animateScrollBy(value, animationSpec)

    override suspend fun requestScrollToItem(index: Int, scrollOffset: Int) =
        grid.requestScrollToItem(index, scrollOffset)
}

private class GridCollectionItem(override val data: LazyGridItemInfo) : LazyCollectionItemInfo<LazyGridItemInfo> {
    override val index get() = data.index
    override val key get() = data.key
    override val offset get() = data.offset
    override val size get() = data.size
}
