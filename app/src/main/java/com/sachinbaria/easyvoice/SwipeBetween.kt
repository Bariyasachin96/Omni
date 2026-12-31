package com.sachinbaria.easyvoice

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

// 48dp, not px: a draggable reports raw pixels, so a pixel constant is a different distance on every phone.
// Restored 2026-09-17 at the owner's request; Voice setup's swipe uses the same. CODE_NOTES, "the swipe distance".
val SWIPE_THRESHOLD = 48.dp

// ONE SWIPE, TWO SCREENS (2026-12-31, owner through main: "whether they are used or not, there should not be double
// things"). The tab row and Voice setup's languages move by the same threshold drag, and this was that gesture written
// twice: the same 48dp, the same two branches, the same reset. Compose's pager is deliberately NOT used - a scroll
// container auto-scrolls under TalkBack, which is why the tab row is a Box (CODE_NOTES, "a Box, not a pager") - so the
// gesture stays ours, and now it lives in one place that both screens ask for a Modifier.
//
// Acted on ONCE, on release, when the drag has passed the threshold: a drag that never reaches it does nothing.
// Leftwards is next on both screens (owner, 2026-10-29).
// AN EXTENSION ON MODIFIER, because that is what a Modifier factory is (lint ModifierFactoryExtensionFunction, and it is
// right: this returns a Modifier and composes state, so it reads at the call site as the rest of the chain does).
@Composable
fun Modifier.swipeBetweenPages(onNext: () -> Unit, onPrevious: () -> Unit): Modifier {
    var dragTotal by remember { mutableFloatStateOf(0f) }
    val thresholdPx = with(LocalDensity.current) { SWIPE_THRESHOLD.toPx() }
    return this.draggable(
        orientation = Orientation.Horizontal,
        state = rememberDraggableState { delta -> dragTotal += delta },
        onDragStarted = { dragTotal = 0f },
        onDragStopped = {
            if (dragTotal <= -thresholdPx) onNext() else if (dragTotal >= thresholdPx) onPrevious()
            dragTotal = 0f
        }
    )
}
