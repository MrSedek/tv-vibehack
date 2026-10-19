package com.gathin.tvcompanion.ui

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.gathin.tvcompanion.CompanionApp
import com.gathin.tvcompanion.R
import com.gathin.tvcompanion.service.TvLinkService
import com.gathin.tvcompanion.tv.WifiWatch

/** The app's only activity: the setup until both pairings are done, then the app itself. */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        val link = CompanionApp.link
        // The system may have dropped the request since the phone started.
        WifiWatch.registerWakeups(this)
        setContent {
            CompanionTheme {
                var setUp by remember { mutableStateOf(link.store.isSetUp) }
                if (!setUp) {
                    SetupScreen(link, SetupStep.FIND, onDone = { setUp = true })
                } else {
                    // The remote screen and its tabs take this place.
                    Box(
                        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(stringResource(R.string.app_name))
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // The link service holds the link; coming to the front brings it up, wherever the phone is.
        if (CompanionApp.link.store.isSetUp) TvLinkService.start(this, "app")
    }
}
