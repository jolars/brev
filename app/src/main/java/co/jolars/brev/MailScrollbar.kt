package co.jolars.brev

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@Composable
internal fun MailColumn(
    modifier: Modifier,
    state: LazyListState = rememberLazyListState(),
    variableHeights: Boolean = false,
    contentPadding: PaddingValues,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: LazyListScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier,
            state,
            contentPadding,
            verticalArrangement = verticalArrangement,
            content = content,
        )
        key(state) { MailScrollbar(state, variableHeights) }
    }
}

internal data class ScrollThumb(val top: Float, val height: Float, val scale: Float)

internal fun scrollThumb(
    viewport: Float,
    above: Float,
    below: Float,
    minimum: Float,
): ScrollThumb? {
    val range = above + below
    if (range <= 0f || viewport <= minimum) return null
    val height = (viewport * viewport / (viewport + range)).coerceAtLeast(minimum)
    val travel = viewport - height
    if (travel <= 0f) return null
    return ScrollThumb(travel * (above / range), height, range / travel)
}

@Composable
private fun BoxScope.MailScrollbar(state: LazyListState, variableHeights: Boolean) {
    val density = LocalDensity.current
    val alpha = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }
    var thumb by remember { mutableStateOf<ScrollThumb?>(null) }
    LaunchedEffect(state) {
        snapshotFlow { dragging || state.isScrollInProgress }
            .collectLatest { active ->
                if (active) alpha.snapTo(1f)
                else if (alpha.value > 0f) alpha.animateTo(0f, tween(240, delayMillis = 950))
            }
    }
    LaunchedEffect(state, density, variableHeights) {
        val minimum = with(density) { 48.dp.toPx() }
        val estimate = with(density) { 88.dp.roundToPx() }
        // Remember measured heights in threads so a tall message scrolling out of view
        // does not change the estimate for every other message in the conversation.
        var heights = IntArray(0)
        snapshotFlow { state.layoutInfo }
            .collect { layout ->
                val rows = layout.visibleItemsInfo
                val count = layout.totalItemsCount
                if (rows.isEmpty() || (!state.canScrollForward && !state.canScrollBackward)) {
                    thumb = null
                    return@collect
                }
                val gap = layout.mainAxisItemSpacing
                if (variableHeights) {
                    if (heights.size != count) heights = IntArray(count) { estimate }
                    for (row in rows) heights[row.index] = row.size
                }
                val average = rows.sumOf { it.size }.toFloat() / rows.size
                fun outside(start: Int, end: Int): Float {
                    if (!variableHeights) return (end - start) * (average + gap)
                    return (start until end).sumOf { heights[it] + gap }.toFloat()
                }
                val first = rows.first()
                val last = rows.last()
                val viewport = layout.viewportSize.height.toFloat()
                val above = outside(0, first.index) - first.offset
                val below =
                    outside(last.index + 1, count) +
                        last.offset +
                        last.size +
                        layout.beforeContentPadding +
                        layout.afterContentPadding - viewport
                thumb =
                    scrollThumb(viewport, above.coerceAtLeast(0f), below.coerceAtLeast(0f), minimum)
            }
    }
    val bar = thumb ?: return
    if (!dragging && alpha.value == 0f) return
    val scope = rememberCoroutineScope()
    val drag = rememberDraggableState { delta ->
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val distance = delta * bar.scale
            val layout = state.layoutInfo
            val rows = layout.visibleItemsInfo
            if (variableHeights || rows.isEmpty() || abs(distance) < layout.viewportSize.height) {
                state.scrollBy(distance)
            } else {
                // Jump across large mailboxes without composing the intervening rows.
                val stride = (rows.sumOf { it.size }.toFloat() / rows.size).coerceAtLeast(1f)
                val target =
                    (state.firstVisibleItemIndex +
                            (state.firstVisibleItemScrollOffset + distance) / stride)
                        .coerceIn(0f, layout.totalItemsCount - 1f)
                state.scrollToItem(target.toInt(), ((target % 1f) * stride).roundToInt())
            }
        }
    }
    Box(
        Modifier.align(AbsoluteAlignment.TopRight)
            .absoluteOffset { IntOffset(0, bar.top.roundToInt()) }
            .width(28.dp)
            .height(with(density) { bar.height.toDp() })
            .graphicsLayer { this.alpha = alpha.value }
            .testTag("mail-scrollbar")
            .draggable(
                drag,
                Orientation.Vertical,
                startDragImmediately = true,
                onDragStarted = {
                    dragging = true
                    state.stopScroll()
                },
                onDragStopped = { dragging = false },
            ),
        contentAlignment = AbsoluteAlignment.CenterRight,
    ) {
        Box(
            Modifier.absolutePadding(right = 3.dp)
                .fillMaxHeight()
                .width(if (dragging) 6.dp else 3.dp)
                .background(
                    MaterialTheme.colorScheme.onSurface.copy(alpha = if (dragging) 0.72f else 0.4f),
                    CircleShape,
                )
        )
    }
}
