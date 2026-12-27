package com.sachinbaria.easyvoice
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import kotlin.math.roundToInt
import androidx.compose.material3.Surface
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.window.core.layout.WindowSizeClass

// THE APP IS PITCH BLACK, AND THE PALETTE IS STILL THE LIBRARY'S (owner, 2026-09-17): one scheme, not the phone's.
// Every colour below is a MATERIAL TONE read out of the pinned jar's bytecode with javap, not a recalled hex.
// CODE_NOTES, "the palette".
private val EvBlack = Color(0xFF000000)       // PaletteTokens.Neutral0
private val EvDarkPurple = Color(0xFF6750A4)  // PaletteTokens.Primary40
private val EvWhite = Color(0xFFFFFFFF)       // PaletteTokens.Primary100

// THE APP FOLLOWS THE PHONE AGAIN (owner, 2026-09-22): the pitch-black request is now the DARK HALF, and both schemes
// are the same SIX overrides over Material's own baselines. CODE_NOTES, "the app follows the phone again".
private val EvDarkColorScheme = darkColorScheme(
    // Both roles: `background` is what Surface paints and `surface` is what Scaffold, ListItem and every container default to.
    background = EvBlack,
    surface = EvBlack,
    // The button pair: `primaryContainer` is also what the top app bar draws, so the bar follows this one line.
    primaryContainer = EvDarkPurple,
    onPrimaryContainer = EvWhite,
    // The filter chip's fill is its ONLY boundary (FilterChip sets selectedBorderColor to Transparent), so this pair is
    // 3.26:1 where the baseline's #4A4458 was 2.26:1.
    secondaryContainer = EvDarkPurple,
    onSecondaryContainer = EvWhite,
)

private val EvLightColorScheme = lightColorScheme(
    background = EvWhite,
    surface = EvWhite,
    primaryContainer = EvDarkPurple,
    onPrimaryContainer = EvWhite,
    secondaryContainer = EvDarkPurple,
    onSecondaryContainer = EvWhite,
)

@Composable
fun EasyVoiceTheme(
    // isSystemInDarkTheme is the same predicate SystemBarStyle.auto uses for the bar icons, so the window and the colours
    // cannot disagree; the parameter stays explicit so ATF renders both schemes.
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(colorScheme = if (darkTheme) EvDarkColorScheme else EvLightColorScheme) {
        Surface(
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            // The Surface fills the WHOLE window so the colour paints behind both bars; only the content is inset.
            modifier = Modifier.fillMaxSize()
        ) {
            // WINDOW INSETS, ONE PLACE, EVERY SCREEN: targetSdk 37 and Android 15+ draw every app edge to edge, so content starts
            // under the status bar. This is the ONLY place the app pads. safeDrawing, not systemBars: it clears the notch and
            // moves content off the keyboard. CODE_NOTES, "window insets".
            Box(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                content()
                // THE APP'S MESSAGES, ONE HOST, EVERY SCREEN (2026-12-26): see InAppMessage.kt.
                InAppMessageHost(Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
    }
}

// WINDOW SIZE CLASSES: read currentWindowAdaptiveInfoV2(), NOT the deprecated currentWindowAdaptiveInfo (androidx's own
// api/current.txt). It is the WINDOW, never the device - split-screen, desktop windowing and a folded inner display
// all give less than the screen - so it is read per composition rather than cached.
@Composable
fun evWindowSizeClass(): WindowSizeClass = currentWindowAdaptiveInfoV2().windowSizeClass

// A short window is Google's own worked example: medium WIDTH, compact HEIGHT, where a top app bar costs more than it gives.
@Composable
fun evIsCompactHeight(): Boolean =
    !evWindowSizeClass().isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND)

// The content measure: capped at the expanded breakpoint and centred, because Material's answer to a wider window is a
// second PANE, not a wider line. Nullable rather than Dp.Unspecified on purpose: Dp.Unspecified is Dp(NaN) and NaN
// never equals NaN, so `x == Dp.Unspecified` is ALWAYS false.
@Composable
private fun evContentMaxWidth(): Dp? =
    if (evWindowSizeClass().isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND))
        WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND.dp
    else null

@Composable
fun ResponsiveContent(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(0.dp),
    content: @Composable () -> Unit
) {
    val maxWidth = evContentMaxWidth()
    Box(
        modifier = modifier.fillMaxSize().padding(padding),
        contentAlignment = Alignment.TopCenter
    ) {
        Box(
            modifier = if (maxWidth == null) Modifier.fillMaxWidth()
                       else Modifier.fillMaxWidth().widthIn(max = maxWidth)
        ) { content() }
    }
}

// Colour and motion -> "Remove animations": the startup spinner is the only animation the app owns. The value comes from
// Compose, so reading it SUBSCRIBES and the spinner goes the moment the setting is switched; hiding it is more than
// the library does, because at a scale of 0 Compose FREEZES the ring. CODE_NOTES, "remove animations".
@Composable
fun animationsEnabled(): Boolean {
    val scope = rememberCoroutineScope()
    val scale = try {
        scope.coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    } catch (_: Exception) { 1f }
    return scale != 0f
}

// ROLE, STATE AND CLICK COME FROM THE COMPONENTS, NEVER FROM US (owner, 2026-09-29): toggleable, selectable, Button,
// Tab, FilterChip, menuAnchor. The words a reader speaks are androidx's own strings. What is still ours is the NAME
// (INVARIANTS #7), collectionItemInfo, and the slider's "100 of 500". CODE_NOTES, "role, state and click".

// THE SYSTEM'S OWN HAPTIC TICK (owner, 2026-09-29): LocalHapticFeedback, not a vibrator, so the feel is the phone's, the
// user's touch-feedback setting is obeyed and no VIBRATE permission is needed. Only a toggle and a dropdown item
// tick - not buttons, tabs or sliders. CODE_NOTES, "the system's own haptic tick".
fun HapticFeedback.toggled(on: Boolean) =
    performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)

// NEVER PUT accessibilityClassName ON A NODE THAT ALSO HAS A ROLE: it states the role TWICE, the "button button" the
// owner heard on 2026-09-03. CODE_NOTES, "the role and the non-TalkBack reader".

// SilentText: a label that is DRAWN and adds nothing to the semantics tree, so the component's own role, state and
// click land on the ONE focused node with the caller's name. USE IT ONLY INSIDE A CONTROL THAT CARRIES THE SAME
// WORDS AS ITS NAME. CODE_NOTES, "SilentText".
@Composable
fun SilentText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
) {
    val measurer = rememberTextMeasurer()
    val drawnColor = color.takeOrElse { style.color.takeOrElse { LocalContentColor.current } }
    val drawnStyle = style.merge(TextStyle(color = drawnColor))
    Layout(
        content = {},
        modifier = modifier.drawBehind {
            drawText(
                measurer.measure(
                    text, drawnStyle,
                    constraints = Constraints(maxWidth = size.width.roundToInt()),
                    layoutDirection = layoutDirection, density = this
                )
            )
        }
    ) { _, constraints ->
        val laid = measurer.measure(
            text, drawnStyle,
            constraints = Constraints(maxWidth = constraints.maxWidth),
            layoutDirection = layoutDirection, density = this
        )
        layout(
            constraints.constrainWidth(laid.size.width),
            constraints.constrainHeight(laid.size.height),
            mapOf(
                FirstBaseline to laid.firstBaseline.roundToInt(),
                LastBaseline to laid.lastBaseline.roundToInt()
            )
        ) {}
    }
}

// EvButton: ONE button type, so the name, the role, the disabled state and the icon placement are decided in one place
// (owner, 2026-09-04). `outlined = true` is the Material emphasis ladder, not decoration, and the icon is LEADING
// with no description of its own. CODE_NOTES, "EvButton".
@Composable
fun EvButton(
    label: String,
    modifier: Modifier = Modifier,
    iconRes: Int = 0,
    enabled: Boolean = true,
    outlined: Boolean = false,
    // A longer name for a reader where several buttons share one label (a list of Delete buttons): it must still contain
    // the label (WCAG 2.5.3, Label in Name).
    name: String? = null,
    onClick: () -> Unit,
) {
    val spoken = name ?: label
    val described = modifier.semantics { contentDescription = spoken }
    // Material's own recipe for a button with an icon (owner, 2026-09-29): ButtonDefaults.IconSize, IconSpacing and
    // ButtonWithIconContentPadding, not numbers of ours.
    val padding = if (iconRes != 0) ButtonDefaults.ButtonWithIconContentPadding else ButtonDefaults.ContentPadding
    val body: @Composable RowScope.() -> Unit = {
        if (iconRes != 0) {
            Icon(
                painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize)
            )
            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
        }
        // Drawn only: a Text here would give the button a semantics child - see SilentText.
        SilentText(label)
    }
    if (outlined) {
        OutlinedButton(onClick = onClick, modifier = described, enabled = enabled, contentPadding = padding, content = body)
    } else {
        // It reads the CONTAINER pair, NOT primary/onPrimary, and that is why the theme overrides primaryContainer: making those
        // the dark purple would repaint the OutlinedButton's label, which is `primary` too, and #6750A4 on black is 3.26:1 -
        // fine for a fill, a failure for text. Only the two enabled colours are named: the disabled pair stays ButtonDefaults'
        // own, so a greyed-out button does not still look pressable.
        Button(
            onClick = onClick,
            modifier = described,
            enabled = enabled,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            ),
            contentPadding = padding,
            content = body
        )
    }
}
