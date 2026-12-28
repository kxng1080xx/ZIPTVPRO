package com.ziptv.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** v9's tokens (src/style.css --rd-*), so v10 looks like the app users know. */
object Z {
    val bg = Color(0xFF090B11)            // --rd-bg-base
    val surface = Color(0xFF0F1218)       // --rd-glass-panel over bg
    val surfaceHigh = Color(0xFF181C25)   // hover / selected rows
    val outline = Color(0x12FFFFFF)       // --rd-hairline
    val text = Color(0xFFF3F4F6)          // --text-primary
    val textMuted = Color(0xFF9CA3AF)     // --text-secondary
    val accent = Color(0xFF3B82F6)        // --rd-accent-solid
    val accent2 = Color(0xFF06B6D4)       // gradient end (cyan)
    val accentGradient = androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFF3B82F6), Color(0xFF06B6D4)))
    val activeTint = androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color(0x3338BDF8), Color(0x0D38BDF8)))
    val activeBorder = Color(0x4738BDF8)  // --rd-active-border
    val focus = Color(0xFF38BDF8)         // --rd-focus
    val live = Color(0xFFEF4444)          // --accent-red
    val gold = Color(0xFFEAB308)
}

val LocalDevice = staticCompositionLocalOf { DeviceClass.Desktop }
val LocalLogoTransform = staticCompositionLocalOf<coil3.transform.Transformation?> { null }

private val type = Typography(
    headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun ZipTheme(device: DeviceClass, content: @Composable () -> Unit) {
    val base = LocalDensity.current
    // Android TV already maps 1080p to a 960dp-wide "10-foot" canvas; an extra zoom
    // (tried 1.12x) made posters huge and pushed the rail off-screen. Slightly denser instead.
    val density = if (device == DeviceClass.Tv) Density(base.density * 0.9f, base.fontScale) else base
    // LocalContentColor: Text outside a Material Surface would otherwise default to black.
    CompositionLocalProvider(
        LocalDevice provides device,
        LocalDensity provides density,
        androidx.compose.material3.LocalContentColor provides Z.text,
    ) {
        MaterialTheme(
            colorScheme = darkColorScheme(
                primary = Z.accent, onPrimary = Color.White,
                background = Z.bg, onBackground = Z.text,
                surface = Z.surface, onSurface = Z.text,
                surfaceVariant = Z.surfaceHigh, onSurfaceVariant = Z.textMuted,
                outline = Z.outline, error = Z.live,
            ),
            typography = type,
            content = content,
        )
    }
}

/**
 * Focus = the only cursor on a TV, so it must be unmistakable: v9's sky-blue ring + slight lift.
 * On touch it never shows (nothing gains focus without a keyboard).
 * Put it BEFORE clickable/focusable in the chain so it observes that element.
 */
fun Modifier.focusRing(shape: Shape = RoundedCornerShape(12.dp), lift: Float = 1.04f): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) lift else 1f, tween(140), label = "focusScale")
    this
        .onFocusChanged { focused = it.isFocused || it.hasFocus }
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .border(if (focused) 3.dp else 0.dp, if (focused) Z.focus else Color.Transparent, shape)
}

/** Artwork with its title underneath. Ring, rounding and press effect belong to the art only, so corners never cut into the text. */
@Composable
fun ArtCard(modifier: Modifier = Modifier, ratio: Float = 2f / 3f, enabled: Boolean = true, onClick: () -> Unit,
            art: @Composable BoxScope.() -> Unit, text: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    val press = remember { MutableInteractionSource() }
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.04f else 1f, tween(140), label = "focusScale")
    Column(modifier.onFocusChanged { focused = it.hasFocus }.graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(press, indication = null, enabled = enabled, onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(ratio).border(if (focused) 3.dp else 0.dp, if (focused) Z.focus else Color.Transparent, shape)
            .clip(shape).background(Z.surfaceHigh).indication(press, ripple()), contentAlignment = Alignment.Center, content = art)
        text()
    }
}

/** Runs a full-width block past its container's side padding, out to the screen edges. */
fun Modifier.bleed(side: Dp): Modifier = layout { m, c ->
    val e = side.roundToPx()
    val w = c.maxWidth + 2 * e
    val p = m.measure(c.copy(minWidth = w, maxWidth = w))
    layout(c.maxWidth, p.height) { p.place(-e, 0) }
}

/** TV: the D-pad landing on a text field must not pop the on-screen keyboard; it opens when you press OK (see [okOpensKeyboard]). */
@Composable
fun tvKeyboard(base: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default) =
    if (LocalDevice.current == DeviceClass.Tv) base.copy(showKeyboardOnFocus = false) else base

/**
 * TV: OK on a focused text field opens the keyboard (pair with [tvKeyboard]), and the D-pad arrows move focus
 * out of the field instead of getting trapped moving the text cursor. Elsewhere: no change.
 */
fun Modifier.okOpensKeyboard(): Modifier = composed {
    if (LocalDevice.current != DeviceClass.Tv) return@composed Modifier
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    Modifier.onPreviewKeyEvent { e ->
        val down = e.type == KeyEventType.KeyDown
        when (e.key) {
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { if (down) keyboard?.show(); true }
            Key.DirectionUp -> { if (down) focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Up); true }
            Key.DirectionDown -> { if (down) focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Down); true }
            Key.DirectionLeft -> { if (down) focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Left); true }
            Key.DirectionRight -> { if (down) focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Right); true }
            else -> false
        }
    }
}
