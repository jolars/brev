package co.jolars.brev

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.ui.input.pointer.pointerInput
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

@Composable
internal fun SwipeRow(model: MailModel, letter: Letter, content: @Composable () -> Unit) {
    val settings = model.swipes
    val enabled =
        !model.busy &&
            (settings.left.availableIn(letter.folder) || settings.right.availableIn(letter.folder))
    var drag by remember(settings, enabled) { mutableFloatStateOf(0f) }
    val offset by
        animateFloatAsState(
            if (settings.action(letter.folder, drag) == null) 0f else drag,
            animationSpec = if (drag == 0f) spring() else snap(),
            label = "Message swipe",
        )
    val gestures =
        if (!enabled) Modifier
        else
            Modifier.pointerInput(letter.key, settings) {
                detectHorizontalDragGestures(
                    onDragCancel = { drag = 0f },
                    onDragEnd = {
                        if (abs(drag) >= size.width * 0.35f) {
                            settings.action(letter.folder, drag)?.let { model.move(letter, it) }
                        }
                        drag = 0f
                    },
                ) { _, delta ->
                    drag += delta
                }
            }
    Box(Modifier.clipToBounds().then(gestures)) {
        settings.action(letter.folder, offset)?.let { action ->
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
