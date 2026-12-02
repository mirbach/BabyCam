package com.babycam.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.babycam.R

/**
 * "Nightlight" palette: dark-first and low-glare for night-time check-ins.
 * Deep plum ground, warm amber light, coral for stop actions.
 */
object Nightlight {
    val Ground = Color(0xFF15122B)
    val Deep = Color(0xFF0D0B1C)
    val Video = Color(0xFF0B0A17)
    val Card = Color(0xFF251F45)
    val CardLow = Color(0xFF1D1838)
    val Raised = Color(0xFF322A5E)
    val Line = Color(0xFF332C5C)
    val Ink = Color(0xFFF3EEFC)
    val Muted = Color(0xFFB7AED6)
    val Amber = Color(0xFFFFBE7A)
    val OnAmber = Color(0xFF2A1A05)
    val Coral = Color(0xFFFF8A7A)
    val OnCoral = Color(0xFF2B0B06)
    val Lilac = Color(0xFFC9B6FF)
    val Paper = Color(0xFFF7F3FF)
    /** Translucent ground for controls floating over video. */
    val Glass = Color(0xE015122B)
    val GlassLight = Color(0xB815122B)
}

private val NightScheme = darkColorScheme(
    primary = Nightlight.Amber,
    onPrimary = Nightlight.OnAmber,
    primaryContainer = Color(0xFF4A3418),
    onPrimaryContainer = Color(0xFFFFDDB8),
    secondary = Nightlight.Lilac,
    onSecondary = Color(0xFF221A45),
    secondaryContainer = Nightlight.Raised,
    onSecondaryContainer = Nightlight.Ink,
    tertiary = Nightlight.Lilac,
    onTertiary = Color(0xFF221A45),
    background = Nightlight.Ground,
    onBackground = Nightlight.Ink,
    surface = Nightlight.Ground,
    onSurface = Nightlight.Ink,
    surfaceVariant = Nightlight.Card,
    onSurfaceVariant = Nightlight.Muted,
    surfaceContainerLowest = Nightlight.Deep,
    surfaceContainerLow = Nightlight.CardLow,
    surfaceContainer = Color(0xFF221D40),
    surfaceContainerHigh = Nightlight.Card,
    surfaceContainerHighest = Color(0xFF2E2754),
    surfaceBright = Color(0xFF3A3360),
    surfaceDim = Nightlight.Deep,
    outline = Color(0xFF6A6198),
    outlineVariant = Nightlight.Line,
    error = Nightlight.Coral,
    onError = Nightlight.OnCoral,
    errorContainer = Color(0xFF5C1F17),
    onErrorContainer = Color(0xFFFFDAD4),
    inverseSurface = Nightlight.Ink,
    inverseOnSurface = Nightlight.Ground,
    inversePrimary = Color(0xFF8A5100),
)

/** Daytime variant of the same idea, used when the system is in light mode. */
private val DayScheme = lightColorScheme(
    primary = Color(0xFF8A5100),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDDB8),
    onPrimaryContainer = Color(0xFF2C1600),
    secondary = Color(0xFF5B4E9A),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6DEFF),
    onSecondaryContainer = Color(0xFF1D1838),
    tertiary = Color(0xFF5B4E9A),
    onTertiary = Color.White,
    background = Color(0xFFFCF8FF),
    onBackground = Color(0xFF1D1838),
    surface = Color(0xFFFCF8FF),
    onSurface = Color(0xFF1D1838),
    surfaceVariant = Color(0xFFEDE7F8),
    onSurfaceVariant = Color(0xFF4D4668),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF6F1FD),
    surfaceContainer = Color(0xFFF1EBFB),
    surfaceContainerHigh = Color(0xFFEDE7F8),
    surfaceContainerHighest = Color(0xFFE7E0F4),
    surfaceBright = Color(0xFFFCF8FF),
    surfaceDim = Color(0xFFDDD6EA),
    outline = Color(0xFF7E7699),
    outlineVariant = Color(0xFFD3CBE6),
    error = Color(0xFFB4382A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD4),
    onErrorContainer = Color(0xFF410002),
    inverseSurface = Nightlight.Ground,
    inverseOnSurface = Nightlight.Ink,
    inversePrimary = Nightlight.Amber,
)

private val NightShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

private val NightType = Typography().let { t ->
    t.copy(
        displaySmall = t.displaySmall.copy(fontWeight = FontWeight.ExtraBold),
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.Bold),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.Bold),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.Bold),
        titleSmall = t.titleSmall.copy(fontWeight = FontWeight.Bold),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.Bold),
        labelMedium = t.labelMedium.copy(fontWeight = FontWeight.Bold),
    )
}

@Composable
fun BabyCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) NightScheme else DayScheme,
        shapes = NightShapes,
        typography = NightType,
        content = content,
    )
}

/** Top bar with a round back button, a bold title and optional trailing content. */
@Composable
fun BabyTopBar(title: String, onBack: () -> Unit, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding()
            // On its side the phone's camera cutout or button bar sits left or right of the bar.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            // Height is scarce in landscape, so the bar is a little slimmer there.
            .padding(horizontal = 16.dp, vertical = if (isLandscape()) 6.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            onClick = onBack,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(44.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), Modifier.size(20.dp))
            }
        }
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        trailing()
    }
}

/** Small rounded chip with a coloured dot, used for live / status labels. */
@Composable
fun StatusPill(
    text: String,
    dot: Color,
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    content: Color = MaterialTheme.colorScheme.onSurface,
) {
    Row(
        modifier.background(container, CircleShape).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(8.dp).background(dot, CircleShape))
        Text(text, color = content, style = MaterialTheme.typography.labelLarge)
    }
}

/** Full-width, tall primary action. [danger] paints it coral for stop actions. */
@Composable
fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, danger: Boolean = false) {
    val c = MaterialTheme.colorScheme
    Button(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        colors = if (danger) ButtonDefaults.buttonColors(containerColor = c.error, contentColor = c.onError)
        else ButtonDefaults.buttonColors(),
        modifier = modifier.fillMaxWidth().height(56.dp),
    ) { Text(text, style = MaterialTheme.typography.titleMedium) }
}

/** Secondary action on a soft raised background. */
@Composable
fun SoftButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    Button(
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        colors = ButtonDefaults.buttonColors(containerColor = c.surfaceContainerHigh, contentColor = c.onSurface),
        modifier = modifier.height(48.dp),
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

/** Outlined, rounded variant for low-emphasis actions. */
@Composable
fun LineButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.height(48.dp),
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}
