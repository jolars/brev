package co.jolars.brev

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal class BrevPalette(val dark: Boolean) {
    val colors =
        if (dark)
            darkColorScheme(
                primary = Color(0xff9ed5bd),
                onPrimary = Color(0xff00382d),
                background = Color(0xff111816),
                surface = Color(0xff111816),
                surfaceContainerLow = Color(0xff1c2522),
                surfaceContainerLowest = Color(0xff101115),
                onSurface = Color(0xffe6ece9),
                onSurfaceVariant = Color(0xffaab9b2),
            )
        else
            lightColorScheme(
                primary = Color(0xff374151),
                onPrimary = Color.White,
                primaryContainer = Color(0xffdce2eb),
                onPrimaryContainer = Color(0xff202733),
                secondary = Color(0xff4b5563),
                secondaryContainer = Color(0xffd9dee6),
                onSecondaryContainer = Color(0xff1f2630),
                background = Color(0xffeff0f4),
                onBackground = Color(0xff202124),
                surface = Color.White,
                onSurface = Color(0xff202124),
                surfaceVariant = Color(0xffe6e8ed),
                onSurfaceVariant = Color(0xff555960),
                surfaceContainerLowest = Color.White,
                surfaceContainerLow = Color.White,
                surfaceContainer = Color.White,
                surfaceContainerHigh = Color.White,
                surfaceContainerHighest = Color(0xffe6e8ed),
                surfaceTint = Color.Transparent,
                inverseSurface = Color(0xff303238),
                inverseOnSurface = Color.White,
                outline = Color(0xff747880),
                outlineVariant = Color(0xffd4d7de),
            )

    val mailbox = if (dark) colors.surfaceContainerLow else colors.background
    val reader = if (dark) Color(0xff191a1f) else colors.background
    val actions = if (dark) colors.surfaceContainerHighest else colors.inverseSurface
    val onActions = if (dark) colors.onSurface else colors.inverseOnSurface
}

internal val lightPalette = BrevPalette(false)
internal val darkPalette = BrevPalette(true)
internal val LocalBrevPalette = staticCompositionLocalOf { lightPalette }

private val typography =
    Typography().let { it.copy(titleLarge = it.titleLarge.copy(lineHeight = 30.sp)) }
private val shapes = Shapes(large = RoundedCornerShape(18.dp))

@Composable
internal fun BrevTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val palette = if (dark) darkPalette else lightPalette
    CompositionLocalProvider(LocalBrevPalette provides palette) {
        MaterialTheme(
            colorScheme = palette.colors,
            typography = typography,
            shapes = shapes,
            content = content,
        )
    }
}
