package com.gathin.tvcompanion.ui

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.gathin.tvcompanion.CompanionApp
import com.gathin.tvcompanion.R
import com.gathin.tvcompanion.bridge.BridgeClient
import com.gathin.tvcompanion.service.TvLinkService
import com.gathin.tvcompanion.tv.TvLink
import com.gathin.tvcompanion.tv.WifiWatch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The app's only activity: the setup until both pairings are done and the user has been through
 * its last step ([Setup.from]), then the tabs. A TV that no longer knows this phone sends it back to
 * the code step, and from there straight to the tabs; a bridge that shows another certificate is
 * paired again from the tabs, as the setup pairs it.
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        val link = CompanionApp.link
        // The system may have dropped the request since the phone started.
        WifiWatch.registerWakeups(this)
        setContent {
            CompanionTheme {
                // Read again whenever the activity is made: the store says how far the setup got.
                var setupFrom by remember {
                    mutableStateOf(Setup.from(link.store.isSetUp, link.store.setupFinished, backgroundAllowed(this@MainActivity)))
                }
                var pairingAgain by rememberSaveable { mutableStateOf(false) }
                val from = setupFrom
                when {
                    from != null -> SetupScreen(link, from, onDone = { setupFrom = null })
                    pairingAgain -> {
                        BackHandler { pairingAgain = false }
                        SetupScreen(link, SetupStep.CODE, onDone = {
                            pairingAgain = false
                            // The Remote client stopped at the refusal; the service connects it again.
                            TvLinkService.start(this@MainActivity, "paired")
                        })
                    }
                    else -> Tabs(link, onPair = { pairingAgain = true })
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val link = CompanionApp.link
        if (!link.store.isSetUp) return
        // The link service holds the link; coming to the front brings it up, wherever the phone is,
        // as long as it is on Wi-Fi. Without it there is no TV to reach; the service would only stop.
        lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (link.wifi.settled() != null) TvLinkService.start(this@MainActivity, "app")
        }
    }

    override fun onResume() {
        super.onResume()
        // Notifications may have been allowed since the service last posted, here or in the settings.
        TvLinkService.renotify()
    }
}

/** The app's tabs, in the bottom bar's order. */
private enum class Tab(@StringRes val label: Int, @DrawableRes val icon: Int) {
    REMOTE(R.string.tab_remote, R.drawable.ic_tab_remote),
    APPS(R.string.tab_apps, R.drawable.ic_tab_apps),
    CONTINUE(R.string.tab_continue, R.drawable.ic_tab_continue),
}

@Composable
private fun Tabs(link: TvLink, onPair: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(Tab.REMOTE) }
    val bridge by link.bridge.link.collectAsStateWithLifecycle()
    val snackbars = remember { SnackbarHostState() }
    val remoteOffline = rememberRemoteOffline(snackbars)
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbars) },
        bottomBar = {
            NavigationBar {
                for (t in Tab.entries) {
                    NavigationBarItem(
                        selected = t == tab,
                        onClick = { tab = t },
                        icon = { Icon(painterResource(t.icon), contentDescription = null) },
                        label = { Text(stringResource(t.label)) },
                        colors = NavigationBarItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.outline),
                    )
                }
            }
        },
    ) { inner ->
        // The keyboard covers the bottom bar; only what it covers beyond that pushes the tab up.
        Column(Modifier.fillMaxSize().padding(inner).consumeWindowInsets(inner).imePadding()) {
            // The bridge no longer tries a TV whose certificate changed. Pairing again forgets the old
            // one and pairs through the TV's Remote service by itself, as in the setup's bridge step.
            if (bridge == BridgeClient.Link.CERT_CHANGED) {
                Notice(R.string.setup_cert_changed, Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp)) {
                    Button(onClick = link.bridge::repair) { Text(stringResource(R.string.setup_repair)) }
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when (tab) {
                    Tab.REMOTE -> RemoteScreen(link, onPair)
                    Tab.APPS -> AppsScreen(link, remoteOffline)
                    Tab.CONTINUE -> ShelfScreen(link, remoteOffline)
                }
            }
        }
    }
}

/** Shows [R.string.remote_offline] in [snackbars]; a tap while it is up adds no second one. */
@Composable
private fun rememberRemoteOffline(snackbars: SnackbarHostState): () -> Unit {
    val scope = rememberCoroutineScope()
    val text = stringResource(R.string.remote_offline)
    return remember(snackbars, scope, text) {
        var shown: Job? = null
        { if (shown?.isActive != true) shown = scope.launch { snackbars.showSnackbar(text) } }
    }
}
