package moe.antimony.hoshi.features.comic

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.antimony.hoshi.ui.theme.LocalHoshiEInkMode

/**
 * Follows Hoshi's e-ink mode inside the comic reader. Hoshi's theme already makes the chrome pure
 * black and white; this removes what still animates or flashes: ripples and spinning indicators.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComicEInkScope(content: @Composable () -> Unit) {
    if (LocalHoshiEInkMode.current) {
        CompositionLocalProvider(LocalRippleConfiguration provides null, content = content)
    } else {
        content()
    }
}

/** A spinner on normal screens; a still hourglass on e-ink, where a spinner refreshes the panel nonstop. */
@Composable
internal fun ComicBusyIndicator(size: Dp = 40.dp, strokeWidth: Dp = 4.dp) {
    if (LocalHoshiEInkMode.current) {
        Icon(Icons.Rounded.HourglassEmpty, contentDescription = null, modifier = Modifier.size(size))
    } else {
        CircularProgressIndicator(Modifier.size(size), strokeWidth = strokeWidth)
    }
}

/** Mokuro box outline: a soft grey on LCD, solid black on e-ink (greys dither on a 1-bit refresh). */
@Composable
internal fun comicOverlayOutlineColor(): Color =
    if (LocalHoshiEInkMode.current) Color.Black else Color.Black.copy(alpha = 0.45f)
