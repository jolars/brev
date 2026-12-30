package co.jolars.brev

import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun ZoomableReaderPage(page: Any, content: @Composable () -> Unit) {
    var scale by remember(page) { mutableFloatStateOf(1f) }
    var horizontalOffset by remember(page) { mutableFloatStateOf(0f) }
    var viewportWidth by remember { mutableIntStateOf(0) }
    val transform = rememberTransformableState { zoom, pan, _ ->
        val nextScale = (scale * zoom).coerceIn(1f, 4f)
        val center = viewportWidth / 2f
        val anchored = center + (horizontalOffset - center) * (nextScale / scale)
        horizontalOffset = (anchored + pan.x).coerceIn(viewportWidth * (1f - nextScale), 0f)
        scale = nextScale
    }

    Box(
        Modifier.fillMaxSize()
            .clipToBounds()
            .onSizeChanged { size ->
                viewportWidth = size.width
                horizontalOffset = horizontalOffset.coerceIn(size.width * (1f - scale), 0f)
            }
            .transformable(transform, canPan = { scale > 1f && abs(it.x) > abs(it.y) })
    ) {
        Box(
            Modifier.layout { measurable, constraints ->
                val width = constraints.maxWidth
                val height = constraints.maxHeight
                val zoom = scale
                // Keep the original line breaks. A shorter list viewport lets the
                // parent list scroll through the entire enlarged page.
                val child =
                    measurable.measure(Constraints.fixed(width, (height / zoom).roundToInt()))
                layout(width, height) {
                    child.placeWithLayer(0, 0) {
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = zoom
                        scaleY = zoom
                        translationX = horizontalOffset
                    }
                }
            }
        ) {
            content()
        }
    }
}
