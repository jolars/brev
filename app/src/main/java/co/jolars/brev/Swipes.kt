package co.jolars.brev

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun SwipeDialog(model: MailModel, close: () -> Unit) {
    val settings = model.swipes
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Swipe gestures") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SwipeOptions("Swipe left", settings.left) {
                    model.setSwipeSettings(settings.copy(left = it))
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                SwipeOptions("Swipe right", settings.right) {
                    model.setSwipeSettings(settings.copy(right = it))
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Done") } },
    )
}

@Composable
private fun SwipeOptions(label: String, current: SwipeAction, choose: (SwipeAction) -> Unit) {
    Column(Modifier.selectableGroup()) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        SwipeAction.entries.forEach { action ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                    current == action,
                    role = Role.RadioButton,
                ) {
                    choose(action)
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(current == action, onClick = null)
                Text(action.name, Modifier.padding(start = 12.dp))
            }
        }
    }
}

// Distances are relative to the initial touch. Once scrolling wins, horizontal
// drift later in the same gesture must never turn it into a mailbox action.
internal class SwipeGesture(private val slop: Float) {
    private var direction = 0f
    val started
        get() = direction != 0f

    var cancelled = false
        private set

    fun update(x: Float, y: Float): Float {
        if (cancelled) return 0f
        if (!started) {
            if (abs(y) >= slop && abs(x) < 2 * abs(y)) {
                cancelled = true
                return 0f
            }
            if (abs(x) < 2 * slop) return 0f
            direction = if (x < 0) -1f else 1f
        }
        return direction * (direction * x - 2 * slop).coerceAtLeast(0f)
    }

    fun commits(x: Float, width: Int) = !cancelled && direction * x >= width * 0.45f && width > 0
}

// The move is already queued. Only the visual row stays until this finishes.
internal class SwipeExit(val action: SwipeAction, start: Float, width: Int) {
    val offset = Animatable(start)
    val remaining = Animatable(1f)
    val target = if (start < 0) -width.toFloat() else width.toFloat()

    suspend fun finish() {
        offset.animateTo(target, tween(160, easing = LinearOutSlowInEasing))
        remaining.animateTo(0f, tween(140))
    }
}

@Composable
internal fun SwipeRow(
    model: MailModel,
    letter: Letter,
    exit: SwipeExit?,
    selecting: Boolean,
    onCommit: (SwipeExit) -> Unit,
    content: @Composable () -> Unit,
) {
    val settings = model.swipes
    val enabled =
        exit == null &&
            !selecting &&
            !model.busy &&
            (settings.left.availableIn(letter.folder) || settings.right.availableIn(letter.folder))
    var drag by remember(settings, enabled) { mutableFloatStateOf(0f) }
    val dragOffset by
        animateFloatAsState(
            if (settings.action(letter.folder, drag) == null) 0f else drag,
            animationSpec = if (drag == 0f) spring() else snap(),
            label = "Message swipe",
        )
    val offset = exit?.offset?.value ?: dragOffset
    val commit by rememberUpdatedState(onCommit)
    val gestures =
        if (!enabled) Modifier
        else
            Modifier.pointerInput(letter.key, settings) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val gesture = SwipeGesture(viewConfiguration.touchSlop)
                    try {
                        while (true) {
                            val change = awaitPointerEvent().changes.singleOrNull() ?: break
                            if (change.id != down.id || change.isConsumed) break
                            val delta = change.position - down.position
                            val offsetX = gesture.update(delta.x, delta.y)
                            if (gesture.cancelled) break
                            if (!change.pressed) {
                                if (drag != 0f && gesture.commits(delta.x, size.width)) {
                                    settings.action(letter.folder, delta.x)?.let {
                                        commit(SwipeExit(it, drag, size.width))
                                    }
                                }
                                break
                            }
                            if (offsetX != 0f && settings.action(letter.folder, offsetX) == null)
                                break
                            drag = offsetX
                            if (gesture.started) change.consume()
                            else if (
                                awaitPointerEvent(PointerEventPass.Final).changes.any {
                                    it.isConsumed
                                }
                            )
                                break
                        }
                    } finally {
                        drag = 0f
                    }
                }
            }
    val collapse =
        if (exit == null) Modifier
        else
            Modifier.layout { measurable, constraints ->
                    val row = measurable.measure(constraints)
                    val height = (row.height * exit.remaining.value).roundToInt()
                    layout(row.width, height) { row.place(0, (height - row.height) / 2) }
                }
                .graphicsLayer { alpha = exit.remaining.value }
    Box(Modifier.clipToBounds().then(collapse).then(gestures)) {
        (exit?.action ?: settings.action(letter.folder, offset))?.let { action ->
            val delete = action == SwipeAction.Delete
            val colors = MaterialTheme.colorScheme
            Row(
                Modifier.matchParentSize()
                    .background(if (delete) colors.error else colors.primary)
                    .padding(horizontal = 16.dp),
                horizontalArrangement =
                    if (offset < 0) Arrangement.Absolute.Right else Arrangement.Absolute.Left,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val color = if (delete) colors.onError else colors.onPrimary
                if (delete) Icon(Icons.Default.Delete, null, tint = color)
                else Icon(painterResource(R.drawable.archive), null, tint = color)
                Text(action.name, Modifier.padding(horizontal = 8.dp), color = color)
            }
        }
        Box(
            Modifier.absoluteOffset { IntOffset(offset.roundToInt(), 0) }
                .background(MaterialTheme.colorScheme.surface)
        ) {
            content()
        }
    }
}
