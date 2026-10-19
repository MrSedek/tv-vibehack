package com.gathin.tvcompanion.ui

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.SystemClock
import android.util.Log
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gathin.tvcompanion.R
import com.gathin.tvcompanion.remote.RemoteClient
import com.gathin.tvcompanion.remote.TextSync
import com.gathin.tvcompanion.remote.proto.RemoteDirection
import com.gathin.tvcompanion.remote.proto.RemoteKeyCode
import com.gathin.tvcompanion.service.TvTileService
import com.gathin.tvcompanion.tv.TvLink
import com.gathin.tvcompanion.tv.TvPower
import com.gathin.tvcompanion.tv.TvStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate

/**
 * The remote: what the TV plays on top, the touchpad, the row of keys and the phone's keyboard for
 * the TV's text fields. Keys work while the Remote service is ready; when the TV no longer knows this
 * phone, [onPair] opens the code step for it.
 */
@Composable
fun RemoteScreen(link: TvLink, onPair: () -> Unit) {
    val state by link.remote.state.collectAsStateWithLifecycle()
    val ready = state is RemoteClient.State.Ready
    // The TV is off with its stick still up (the bridge keeps it awake); a stick in standby can't be reached at all.
    val tvOff = link.power.collectAsStateWithLifecycle().value == TvPower.OFF
    val press: KeyPress = remember(link) { { key, direction, touchedAt -> pressKey(link, key, direction, touchedAt) } }
    var typing by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NowCard(link)
        when (state) {
            RemoteClient.State.Off, RemoteClient.State.Connecting -> Notice(R.string.remote_offline)
            RemoteClient.State.Unpaired -> Notice(R.string.remote_unpaired) {
                Button(onClick = onPair) { Text(stringResource(R.string.setup_code_pair)) }
            }
            is RemoteClient.State.Ready -> Unit
        }
        TouchpadArea(enabled = ready, onKey = press, modifier = Modifier.fillMaxWidth().weight(1f))
        if (tvOff) PowerOnButton { link.turnTvOn() }
        KeyRow(enabled = ready, withPower = !tvOff, press = press)
        if (typing) {
            KeyboardField(link, onClose = { typing = false })
        } else {
            OutlinedButton(onClick = { typing = true }, enabled = ready, modifier = Modifier.fillMaxWidth()) {
                Icon(painterResource(R.drawable.ic_keyboard), contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.remote_keyboard))
            }
        }
        AddTileButton(link.store)
    }
}

/** Offers the "TV" tile for quick settings through the system's own prompt, until it is there. */
@Composable
private fun AddTileButton(store: TvStore) {
    val ctx = LocalContext.current
    var added by remember { mutableStateOf(store.tileAdded) }
    if (added) return
    TextButton(onClick = { askForTile(ctx) { added = true; store.tileAdded = true } }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.remote_add_tile))
    }
}

private fun askForTile(ctx: Context, onAdded: () -> Unit) {
    ctx.getSystemService(StatusBarManager::class.java).requestAddTileService(
        ComponentName(ctx, TvTileService::class.java),
        ctx.getString(R.string.tile_label),
        Icon.createWithResource(ctx, R.drawable.ic_key_power),
        ctx.mainExecutor,
    ) { result ->
        Log.i(TAG, "add tile: $result")
        if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ||
            result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
        ) onAdded()
    }
}

/** Back, Home, volume down and up, mute and power: the keys a TV remote always has. */
@Composable
private fun KeyRow(enabled: Boolean, withPower: Boolean, press: KeyPress) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        KeyButton(R.drawable.ic_key_back, R.string.cd_back, enabled) { press(RemoteKeyCode.KEYCODE_BACK, RemoteDirection.SHORT, it) }
        KeyButton(R.drawable.ic_key_home, R.string.cd_home, enabled) { press(RemoteKeyCode.KEYCODE_HOME, RemoteDirection.SHORT, it) }
        KeyButton(R.drawable.ic_key_volume_down, R.string.cd_volume_down, enabled) {
            press(RemoteKeyCode.KEYCODE_VOLUME_DOWN, RemoteDirection.SHORT, it)
        }
        KeyButton(R.drawable.ic_key_volume_up, R.string.cd_volume_up, enabled) {
            press(RemoteKeyCode.KEYCODE_VOLUME_UP, RemoteDirection.SHORT, it)
        }
        KeyButton(R.drawable.ic_key_mute, R.string.cd_mute, enabled) { press(RemoteKeyCode.KEYCODE_VOLUME_MUTE, RemoteDirection.SHORT, it) }
        if (withPower) {
            KeyButton(R.drawable.ic_key_power, R.string.cd_power, enabled) { press(RemoteKeyCode.KEYCODE_POWER, RemoteDirection.SHORT, it) }
        }
    }
}

/** A key of the row; [onPress] gets the uptime of the touch that pressed it. */
@Composable
private fun KeyButton(@DrawableRes icon: Int, @StringRes description: Int, enabled: Boolean, onPress: (Long) -> Unit) {
    val view = LocalView.current
    val lift = remember { Lift() }
    FilledTonalIconButton(
        onClick = {
            onPress(lift.touchedAt())
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        },
        modifier = Modifier.size(52.dp).recordLift(lift),
        enabled = enabled,
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Icon(painterResource(icon), contentDescription = stringResource(description))
    }
}

/** Turns the TV on, large: the TV is off with its stick still up. */
@Composable
private fun PowerOnButton(onPress: () -> Unit) {
    val view = LocalView.current
    Button(
        onClick = {
            onPress()
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        },
        modifier = Modifier.fillMaxWidth().height(64.dp),
    ) {
        Icon(painterResource(R.drawable.ic_key_power), contentDescription = null)
        Spacer(Modifier.size(12.dp))
        Text(stringResource(R.string.remote_power_on), style = MaterialTheme.typography.titleMedium)
    }
}

/**
 * The phone's keyboard for the focused field on the TV: a change goes to the TV [TYPE_DELAY_MS] after
 * it, with whatever else changed meanwhile, as the edits [TextSync] makes of it. Done presses Enter
 * there and closes the field.
 */
@Composable
private fun KeyboardField(link: TvLink, onClose: () -> Unit) {
    var text by remember { mutableStateOf("") }
    // What the TV's field has had from this one so far.
    var sent by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(Unit) {
        snapshotFlow { text }.conflate().collect {
            delay(TYPE_DELAY_MS)
            sent = sync(link, sent, text)
        }
    }
    BackHandler(onBack = onClose)
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
        leadingIcon = { Icon(painterResource(R.drawable.ic_keyboard), contentDescription = null) },
        placeholder = { Text(stringResource(R.string.remote_keyboard)) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = {
            sent = sync(link, sent, text)
            pressKey(link, RemoteKeyCode.KEYCODE_ENTER, RemoteDirection.SHORT, SystemClock.uptimeMillis())
            onClose()
        }),
        singleLine = true,
    )
}

/** Brings the TV's field from [sent] to [text]; what it holds afterwards. */
private fun sync(link: TvLink, sent: String, text: String): String =
    if (text == sent || link.remote.type(TextSync.edits(sent, text, TextSync.TV_MODE))) text else sent

/** Why something doesn't work (the keys, the link to the TV), with what to do about it, if anything. */
@Composable
internal fun Notice(@StringRes text: Int, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(text), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
            action?.invoke()
        }
    }
}

/** Presses [key] on the TV; the Remote client logs it once written, with the time since [touchedAt]. */
private fun pressKey(link: TvLink, key: RemoteKeyCode, direction: RemoteDirection, touchedAt: Long) {
    if (!link.remote.key(key, direction, touchedAt)) Log.i(TAG, "key ${key.name} ${direction.name} dropped: remote not ready")
}

/**
 * When the finger last lifted off a button. A click comes without the time of the touch that made
 * it; it fires on that lift, which [recordLift] has seen just before.
 */
private class Lift {
    var at = 0L

    /** The lift behind this click; now for a click without one, such as an accessibility action. */
    fun touchedAt(): Long {
        val now = SystemClock.uptimeMillis()
        val lifted = at
        at = 0
        return if (lifted > 0 && now - lifted < LIFT_STALE_MS) lifted else now
    }
}

/** Notes in [lift] each finger lifted on this element, before the element itself sees it. */
private fun Modifier.recordLift(lift: Lift) = pointerInput(lift) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        waitForUpOrCancellation(PointerEventPass.Initial)?.let { lift.at = it.uptimeMillis }
    }
}

private const val TAG = "TvCompanion"

/** How soon a change in the phone's field reaches the TV's. */
private const val TYPE_DELAY_MS = 100L

/** A lift older than this made no click that is happening now. */
private const val LIFT_STALE_MS = 1_000L
