package com.gathin.tvcompanion.ui

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.gathin.tvcompanion.remote.proto.RemoteDirection
import com.gathin.tvcompanion.remote.proto.RemoteKeyCode
import kotlin.math.abs
import kotlin.math.floor

/** Arrow presses a drag on the touchpad has earned: [count] presses of [key]. */
data class Swipe(val key: RemoteKeyCode, val count: Int)

/** How a drag on the phone's touchpad turns into arrow presses on the TV. */
object Touchpad {

    /**
     * The presses that a drag of [dx], [dy] (pixels, y down) earns: along the axis it went further on,
     * one press per [stepPx]; null while it is shorter than a step.
     */
    fun steps(dx: Float, dy: Float, stepPx: Float): Swipe? {
        val horizontal = abs(dx) >= abs(dy)
        val d = if (horizontal) dx else dy
        val count = floor(abs(d) / stepPx).toInt()
        if (count == 0) return null
        val key = when {
            horizontal && d > 0 -> RemoteKeyCode.KEYCODE_DPAD_RIGHT
            horizontal -> RemoteKeyCode.KEYCODE_DPAD_LEFT
            d > 0 -> RemoteKeyCode.KEYCODE_DPAD_DOWN
            else -> RemoteKeyCode.KEYCODE_DPAD_UP
        }
        return Swipe(key, count)
    }
}

/** A key for the TV: which, how, and the uptime of the touch behind it. */
typealias KeyPress = (key: RemoteKeyCode, direction: RemoteDirection, touchedAt: Long) -> Unit

/**
 * The touchpad: a drag presses an arrow for every [STEP] it travels, a tap presses OK, and a finger
 * held still for [HOLD_MS] holds OK down until it lifts. Each press goes to [onKey]; the phone ticks
 * with every step. Takes no touches unless [enabled].
 */
@Composable
fun TouchpadArea(enabled: Boolean, onKey: KeyPress, modifier: Modifier = Modifier) {
    val view = LocalView.current
    val press by rememberUpdatedState(onKey)
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline, shape)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                val stepPx = STEP.toPx()
                awaitEachGesture { touch(stepPx, view) { key, direction, at -> press(key, direction, at) } }
            },
    )
}

/** One touch, from the finger going down to it lifting: a tap, a hold or a drag. */
private suspend fun AwaitPointerEventScope.touch(stepPx: Float, view: View, press: KeyPress) {
    val down = awaitFirstDown()
    var decided: PointerInputChange? = null
    val beforeHold = withTimeoutOrNull(HOLD_MS) {
        decided = liftOrSlop(down)
        true
    } ?: false
    val first = decided
    when {
        !beforeHold -> hold(down, view, press)
        first == null -> Unit
        !first.pressed -> {
            press(RemoteKeyCode.KEYCODE_DPAD_CENTER, RemoteDirection.SHORT, first.uptimeMillis)
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        }
        else -> drag(down, first, stepPx, view, press)
    }
}

/**
 * The change that lifts [down]'s finger or takes it past the touch slop. Null when the touch is
 * cancelled: Compose then lifts the finger with the lift already consumed, and that is no tap.
 */
private suspend fun AwaitPointerEventScope.liftOrSlop(down: PointerInputChange): PointerInputChange? {
    val slop = viewConfiguration.touchSlop
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return null
        if (change.changedToUpIgnoreConsumed()) return change.takeUnless { it.isConsumed }
        if ((change.position - down.position).getDistance() > slop) return change
    }
}

/** OK held down from [HOLD_MS] after [down] until the finger lifts, or the touch ends any other way. */
private suspend fun AwaitPointerEventScope.hold(down: PointerInputChange, view: View, press: KeyPress) {
    press(RemoteKeyCode.KEYCODE_DPAD_CENTER, RemoteDirection.START_LONG, down.uptimeMillis + HOLD_MS)
    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    var liftedAt: Long? = null
    try {
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) {
                // A cancelled touch lifts at the time of its last real event, which may be long past.
                if (!change.isConsumed) liftedAt = change.uptimeMillis
                break
            }
        }
    } finally {
        // Also when the pad goes away mid-hold: the TV must not be left with OK held down.
        press(RemoteKeyCode.KEYCODE_DPAD_CENTER, RemoteDirection.END_LONG, liftedAt ?: SystemClock.uptimeMillis())
    }
}

/**
 * Arrows for a drag that began with [first]. The distance still to turn into presses is measured from
 * [origin]: a step spends its own distance, and the other axis's drift with it, or a long swipe that
 * wanders a little would end in a stray turn.
 */
private suspend fun AwaitPointerEventScope.drag(
    down: PointerInputChange,
    first: PointerInputChange,
    stepPx: Float,
    view: View,
    press: KeyPress,
) {
    var origin = down.position
    var change = first
    while (true) {
        val d = change.position - origin
        val swipe = Touchpad.steps(d.x, d.y, stepPx)
        if (swipe != null) {
            repeat(swipe.count) { press(swipe.key, RemoteDirection.SHORT, change.uptimeMillis) }
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            val travelled = swipe.count * stepPx
            val at = change.position
            origin = when (swipe.key) {
                RemoteKeyCode.KEYCODE_DPAD_RIGHT -> Offset(origin.x + travelled, at.y)
                RemoteKeyCode.KEYCODE_DPAD_LEFT -> Offset(origin.x - travelled, at.y)
                RemoteKeyCode.KEYCODE_DPAD_DOWN -> Offset(at.x, origin.y + travelled)
                else -> Offset(at.x, origin.y - travelled)
            }
        }
        if (!change.pressed) return
        change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return
    }
}

/** The drag that earns one arrow press. */
private val STEP = 48.dp

/** How long a still finger waits before it holds OK down. */
private const val HOLD_MS = 500L

private const val DISABLED_ALPHA = 0.38f
