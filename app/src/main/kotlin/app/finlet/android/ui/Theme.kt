package app.finlet.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

/*
 * Finlet's Material 3 for TV theme. The brand is the accent (Google's
 * baseline blue tones) plus artwork and copy; everything else is the stock
 * dark scheme. Focused buttons and chips use inverseSurface, which gives the
 * Google TV look: the focused control turns near-white with dark text.
 */

private val FinletDark = darkColorScheme(
    primary = Color(0xFFA8C7FA),
    onPrimary = Color(0xFF062E6F),
    primaryContainer = Color(0xFF0842A0),
    onPrimaryContainer = Color(0xFFD3E3FD),
    secondary = Color(0xFFBFC6DC),
    onSecondary = Color(0xFF293041),
    secondaryContainer = Color(0xFF3F4759),
    onSecondaryContainer = Color(0xFFDBE2F9),
    tertiary = Color(0xFFDDBCE0),
    onTertiary = Color(0xFF3F2844),
    background = Color(0xFF0E1013),
    onBackground = Color(0xFFE3E2E6),
    surface = Color(0xFF0E1013),
    onSurface = Color(0xFFE3E2E6),
    surfaceVariant = Color(0xFF23262D),
    onSurfaceVariant = Color(0xFFC4C6D0),
    inverseSurface = Color(0xFFE3E2E6),
    inverseOnSurface = Color(0xFF1B1C1F),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    border = Color(0xFFE3E2E6),
    borderVariant = Color(0xFF8E9099),
    scrim = Color(0xFF000000),
)

/** Phone-Material scheme for the few phone components we use (text fields). */
private val FinletDarkM3 = androidx.compose.material3.darkColorScheme(
    primary = FinletDark.primary,
    onPrimary = FinletDark.onPrimary,
    primaryContainer = FinletDark.primaryContainer,
    onPrimaryContainer = FinletDark.onPrimaryContainer,
    background = FinletDark.background,
    onBackground = FinletDark.onBackground,
    surface = FinletDark.surface,
    onSurface = FinletDark.onSurface,
    surfaceVariant = FinletDark.surfaceVariant,
    onSurfaceVariant = FinletDark.onSurfaceVariant,
    outline = FinletDark.borderVariant,
    error = FinletDark.error,
)

@Composable
fun FinletTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = FinletDark) {
        androidx.compose.material3.MaterialTheme(colorScheme = FinletDarkM3) {
            content()
        }
    }
}

/** Layout constants for a 960 × 540 dp TV canvas (1080p at xhdpi). */
object Dimens {
    /** Overscan-safe insets from the Android TV design guidelines. */
    val SafeHorizontal = 48.dp
    val SafeVertical = 27.dp

    val RowGap = 28.dp
    val CardGap = 16.dp

    val PosterWidth = 124.dp
    val PosterHeight = 186.dp
    val WideWidth = 212.dp
    val WideHeight = 119.dp
    val LibraryWidth = 260.dp
    val LibraryHeight = 146.dp

    val TopBarHeight = 72.dp
}
