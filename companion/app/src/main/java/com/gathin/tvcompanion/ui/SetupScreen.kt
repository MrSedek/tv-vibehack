package com.gathin.tvcompanion.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gathin.tvcompanion.R
import com.gathin.tvcompanion.bridge.BridgeClient
import com.gathin.tvcompanion.remote.PoloPairing
import com.gathin.tvcompanion.remote.RemotePairing
import com.gathin.tvcompanion.service.TvLinkService
import com.gathin.tvcompanion.tv.TvCandidate
import com.gathin.tvcompanion.tv.TvFinder
import com.gathin.tvcompanion.tv.TvLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

/** The setup's steps, in order. */
enum class SetupStep { FIND, CODE, BRIDGE, BACKGROUND }

/** Where the app opens, as far as the setup goes. */
internal object Setup {

    /**
     * Where the app opens: the setup's first step until both pairings are done ([paired]); then its
     * last step, [SetupStep.BACKGROUND], until the user has been through it ([finished]), so an
     * activity recreated there (a rotation, a swipe from recents, the process gone) comes back to it
     * rather than skipping it for good; then the tabs (null). A phone with everything that step asks
     * for [allowed] has nothing left to do there, as with one set up before the step was remembered.
     */
    fun from(paired: Boolean, finished: Boolean, allowed: Boolean): SetupStep? = when {
        !paired -> SetupStep.FIND
        finished || allowed -> null
        else -> SetupStep.BACKGROUND
    }
}

/**
 * Setting up from [start]: [SetupStep.FIND] for a new phone, [SetupStep.CODE] to pair again with the
 * TV already in the store, [SetupStep.BACKGROUND] for a setup left at its last step. [onDone] when
 * every step is through, which the store remembers; from [SetupStep.CODE], once the TV has taken the
 * code.
 */
@Composable
fun SetupScreen(link: TvLink, start: SetupStep, onDone: () -> Unit) {
    var step by rememberSaveable { mutableStateOf(start) }
    // The TV being paired: picked from the list, or the stored one when the setup starts at CODE.
    var host by rememberSaveable { mutableStateOf(link.store.host) }
    var name by rememberSaveable { mutableStateOf(link.store.tvName) }
    // The TV called the last pairing off; the list says so until another TV is picked.
    var failed by rememberSaveable { mutableStateOf(false) }

    BackHandler(enabled = step == SetupStep.CODE && start == SetupStep.FIND) { step = SetupStep.FIND }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val tv = host
            when (if (step == SetupStep.CODE && tv == null) SetupStep.FIND else step) {
                SetupStep.FIND -> FindStep(link.finder, failed) { picked ->
                    host = picked.host
                    name = picked.name
                    failed = false
                    step = SetupStep.CODE
                }
                SetupStep.CODE -> CodeStep(
                    link = link,
                    host = tv!!,
                    name = name,
                    onFailed = {
                        failed = true
                        step = SetupStep.FIND
                    },
                    onPaired = {
                        link.store.host = tv
                        if (name != null) link.store.tvName = name
                        link.store.remotePaired = true
                        // Pairing again keeps the bridge's token: the bridge and background steps are done.
                        if (start == SetupStep.CODE) onDone() else step = SetupStep.BRIDGE
                    },
                )
                SetupStep.BRIDGE -> BridgeStep(link) { step = SetupStep.BACKGROUND }
                SetupStep.BACKGROUND -> BackgroundStep {
                    link.store.setupFinished = true
                    onDone()
                }
            }
        }
    }
}

/** "Choose your TV": what a search finds, and searching again. */
@Composable
private fun ColumnScope.FindStep(finder: TvFinder, failed: Boolean, onPick: (TvCandidate) -> Unit) {
    var round by rememberSaveable { mutableIntStateOf(0) }
    // Null while a search runs.
    var found by remember { mutableStateOf<List<TvCandidate>?>(null) }
    LaunchedEffect(round) {
        found = null
        found = try {
            finder.find()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    Title(R.string.setup_find_title)
    if (failed) Text(stringResource(R.string.setup_code_failed), color = MaterialTheme.colorScheme.error)
    val list = found
    when {
        list == null -> Searching(Modifier.weight(1f))
        list.isEmpty() -> Text(
            stringResource(R.string.setup_find_empty),
            Modifier.weight(1f),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        else -> LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(list, key = TvCandidate::host) { tv -> TvRow(tv) { onPick(tv) } }
        }
    }
    OutlinedButton(onClick = { round++ }, enabled = list != null, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.setup_find_again))
    }
}

@Composable
private fun TvRow(tv: TvCandidate, onClick: () -> Unit) = Surface(
    onClick = onClick,
    modifier = Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(16.dp),
    color = MaterialTheme.colorScheme.surfaceVariant,
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
        Text(tv.name, style = MaterialTheme.typography.titleMedium)
        Text(tv.host, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * "Code from the TV screen": asks the TV at [host] to pair, which puts a code on its screen, and
 * answers with the code typed here. Leaving the step drops the pairing.
 */
@Composable
private fun CodeStep(link: TvLink, host: String, name: String?, onFailed: () -> Unit, onPaired: () -> Unit) {
    var pairing by remember { mutableStateOf<RemotePairing?>(null) }
    var code by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }

    LaunchedEffect(host) {
        val started = try {
            link.remote.startPairing(host, "ТВ-пульт (${link.store.phoneName})")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onFailed()
            return@LaunchedEffect
        }
        pairing = started
        try {
            awaitCancellation()
        } finally {
            started.close()
        }
    }
    LaunchedEffect(pairing) {
        if (pairing != null) focus.requestFocus()
    }

    val ready = pairing != null && !busy
    val pair: () -> Unit = pair@{
        val p = pairing
        if (p == null || busy || code.length != CODE_LENGTH) return@pair
        busy = true
        scope.launch {
            try {
                p.finish(code)
                onPaired()
            } catch (e: PoloPairing.WrongCode) {
                wrong = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onFailed()
            } finally {
                busy = false
            }
        }
    }

    Title(R.string.setup_code_title)
    if (name != null) Text(name, color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedTextField(
        value = code,
        onValueChange = { typed ->
            code = typed.uppercase().filter { it in '0'..'9' || it in 'A'..'F' }.take(CODE_LENGTH)
            wrong = false
        },
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
        enabled = ready,
        textStyle = MaterialTheme.typography.headlineMedium.copy(textAlign = TextAlign.Center, letterSpacing = 8.sp),
        isError = wrong,
        supportingText = if (wrong) ({ Text(stringResource(R.string.setup_code_wrong)) }) else null,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Ascii,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { pair() }),
        singleLine = true,
    )
    Button(onClick = pair, enabled = ready && code.length == CODE_LENGTH, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.setup_code_pair))
    }
    if (!ready) LinearProgressIndicator(Modifier.fillMaxWidth())
}

/**
 * "Confirming on the TV": the bridge pairs through the Remote service on its own; [onHome] once it
 * lets the phone in. A changed certificate is offered a new pairing.
 */
@Composable
private fun ColumnScope.BridgeStep(link: TvLink, onHome: () -> Unit) {
    val ctx = LocalContext.current
    val state by link.bridge.link.collectAsStateWithLifecycle()
    val wifi by link.wifi.network.collectAsStateWithLifecycle()
    val onWifi = wifi != null
    LaunchedEffect(state, onWifi) {
        when (state) {
            // The link service runs the bridge. It is not running yet, or no longer: the process may
            // have been restarted since the code step, or the service gave up on a silent TV or on
            // lost Wi-Fi. It runs only on Wi-Fi, so without it the step waits for Wi-Fi to come back.
            BridgeClient.Link.OFF -> if (onWifi) TvLinkService.start(ctx, "setup")
            BridgeClient.Link.HOME -> onHome()
            else -> Unit
        }
    }

    Title(R.string.setup_bridge_title)
    if (state == BridgeClient.Link.CERT_CHANGED) {
        Text(stringResource(R.string.setup_cert_changed), color = MaterialTheme.colorScheme.error)
        Button(onClick = link.bridge::repair, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.setup_repair))
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Spacer(Modifier.size(12.dp))
            Text(stringResource(R.string.setup_bridge_wait), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    Spacer(Modifier.weight(1f))
}

/**
 * "Background": notifications, then running without battery optimisation, which lets the link
 * service start on its own when the phone comes home. [onDone] whatever the user allowed.
 */
@Composable
private fun ColumnScope.BackgroundStep(onDone: () -> Unit) {
    val ctx = LocalContext.current
    var notifying by remember { mutableStateOf(canNotify(ctx)) }
    var exempt by remember { mutableStateOf(isExempt(ctx)) }
    // Back from a system dialog: see what it allowed.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notifying = canNotify(ctx)
        exempt = isExempt(ctx)
    }
    val askExemption = { if (!isExempt(ctx)) requestExemption(ctx) }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notifying = granted
        // The link service has run since the bridge step; what it posted until now was dropped.
        if (granted) TvLinkService.renotify()
        askExemption()
    }
    val allow = { if (canNotify(ctx)) askExemption() else askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) }

    Title(R.string.setup_background_title)
    Text(stringResource(R.string.setup_background_text), color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.weight(1f))
    if (!notifying || !exempt) {
        Button(onClick = allow, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.setup_background_allow))
        }
        OutlinedButton(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.setup_done))
        }
    } else {
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.setup_done))
        }
    }
}

/** Notifications and running without battery optimisation, all the background step asks for, are both allowed. */
fun backgroundAllowed(ctx: Context): Boolean = canNotify(ctx) && isExempt(ctx)

private fun canNotify(ctx: Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

private fun isExempt(ctx: Context): Boolean =
    ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

/** The system's own dialog for this one app; the app needs it to start its service from the background. */
@SuppressLint("BatteryLife")
private fun requestExemption(ctx: Context) {
    ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${ctx.packageName}".toUri()))
}

@Composable
private fun Title(@StringRes text: Int) = Text(
    stringResource(text),
    Modifier.padding(bottom = 8.dp),
    style = MaterialTheme.typography.headlineMedium,
    fontWeight = FontWeight.SemiBold,
)

@Composable
private fun Searching(modifier: Modifier) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    Spacer(Modifier.height(32.dp))
    CircularProgressIndicator()
}

private const val CODE_LENGTH = 6
