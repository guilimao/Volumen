package dev.volumen.android.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Maximum width of the single-column list screens on tablets. */
private val ListMaxWidth = 760.dp

/** Width available to the navigation host, after any navigation rail or system insets. */
val LocalAppContentWidth = compositionLocalOf<Dp?> { null }

/**
 * Horizontal content padding that centers list screens and caps their width on large displays.
 * Phones and compact foldables are narrower than [ListMaxWidth] and keep the base 16dp padding.
 */
@Composable
fun listHorizontalPadding(): Dp {
    val availableWidth = LocalAppContentWidth.current ?: LocalConfiguration.current.screenWidthDp.dp
    return maxOf(16.dp, (availableWidth - ListMaxWidth) / 2)
}
