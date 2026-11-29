@file:OptIn(ExperimentalMaterial3Api::class)
package com.coldplay.sshtunnel

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

@Composable
fun AppRoot() {
    var tab by rememberSaveable { mutableStateOf(0) }
    var screen by rememberSaveable { mutableStateOf("main") }
    BackHandler(screen != "main") { screen = "main" }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (screen != "main") {
                TopAppBar(
                    title = {
                        Text(
                            when (screen) { "server" -> "SSH server"; "tunnel" -> "Tunnel type"; "export" -> "Share configuration"; "device" -> "This device"; "checker" -> "Host Checker"; else -> "Advanced" }
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = { screen = "main" }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                )
            }
        },
        bottomBar = {
            if (screen == "main") {
                NavigationBar(containerColor = MaterialTheme.colorScheme.background) {
                    listOf("Home", "Log", "Settings", "Help").forEachIndexed { i, label ->
                        NavigationBarItem(
                            selected = tab == i,
                            onClick = { tab = i },
                            icon = {
                                when (i) {
                                    0 -> Icon(Icons.Filled.Home, contentDescription = null)
                                    1 -> LogGlyph()
                                    2 -> Icon(Icons.Filled.Settings, contentDescription = null)
                                    else -> Icon(Icons.Filled.Info, contentDescription = null)
                                }
                            },
                            label = { Text(label) }
                        )
                    }
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (screen) {
                "server" -> ServerScreen()
                "tunnel" -> TunnelScreen()
                "advanced" -> AdvancedScreen()
                "export" -> ExportScreen()
                "device" -> DeviceScreen()
                "checker" -> HostCheckerScreen()
                else -> when (tab) {
                    0 -> HomeScreen(openServer = { screen = "server" }, openTunnel = { screen = "tunnel" })
                    1 -> LogTab()
                    2 -> SettingsTab { screen = it }
                    else -> HelpTab { screen = "checker" }
                }
            }
        }
    }
    CloudFlow.link.value?.let { CloudImportDialog(it) { CloudFlow.link.value = null } }
    ImportFlow.uri.value?.let { ImportDialog(it) { ImportFlow.uri.value = null } }
}
