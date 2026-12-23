// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import org.feiudfyg.az100control.BuildConfig
import org.feiudfyg.az100control.MainViewModel
import org.feiudfyg.az100control.feature.home.HomeScreen
import org.feiudfyg.az100control.feature.settings.SettingsScreen
import org.feiudfyg.az100control.feature.sound.SoundScreen
import org.feiudfyg.az100control.feature.updates.UpdatesScreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Az100App(viewModel: MainViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val destination = TopLevelDestination.entries.getOrElse(selectedTab) {
        TopLevelDestination.HOME
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val saveableStateHolder = rememberSaveableStateHolder()
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current

    LaunchedEffect(state.message, state.error) {
        val text = state.error ?: state.message
        if (text != null) {
            snackbarHostState.showSnackbar(text)
            viewModel.clearMessages()
        }
    }

    // NIA-style lifecycle-aware polling: refresh only while the UI is resumed.
    LaunchedEffect(state.connected, lifecycleOwner) {
        if (!state.connected) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.refreshBattery()
                delay(60_000)
            }
        }
    }

    BackHandler(enabled = destination != TopLevelDestination.HOME) {
        viewModel.selectTab(TopLevelDestination.HOME.ordinal)
    }

    NavigationSuiteScaffold(
        navigationSuiteItems = {
            TopLevelDestination.entries.forEach { itemDestination ->
                val selected = destination == itemDestination
                item(
                    selected = selected,
                    onClick = { viewModel.selectTab(itemDestination.ordinal) },
                    icon = {
                        Icon(
                            imageVector = if (selected) {
                                itemDestination.selectedIcon
                            } else {
                                itemDestination.icon
                            },
                            contentDescription = null,
                        )
                    },
                    label = { Text(itemDestination.label, maxLines = 1) },
                )
            }
        },
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                CenterAlignedTopAppBar(
                    title = { Text(destination.label) },
                    actions = {
                        TextButton(
                            onClick = {
                                if (state.connected) viewModel.disconnect()
                                else viewModel.connect()
                            },
                            enabled = !state.connecting,
                        ) {
                            Text(
                                when {
                                    state.connected -> "Disconnect"
                                    state.connecting -> "Connecting"
                                    else -> "Connect"
                                },
                                maxLines = 1,
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal),
                    ),
                contentAlignment = Alignment.TopCenter,
            ) {
                Box(
                    modifier = Modifier
                        .widthIn(max = 840.dp)
                        .fillMaxSize(),
                ) {
                    Crossfade(
                        targetState = destination,
                        animationSpec = tween(durationMillis = 180),
                        label = "topLevelDestination",
                    ) { target ->
                        saveableStateHolder.SaveableStateProvider(target.name) {
                            when (target) {
                                TopLevelDestination.HOME -> HomeScreen(
                                    state = state,
                                    onAction = viewModel::onAction,
                                    onOpenSound = {
                                        viewModel.selectTab(TopLevelDestination.SOUND.ordinal)
                                    },
                                )
                                TopLevelDestination.SOUND -> SoundScreen(state, viewModel::onAction)
                                TopLevelDestination.UPDATES -> UpdatesScreen(state, viewModel::onAction)
                                TopLevelDestination.SETTINGS -> SettingsScreen(
                                    state = state,
                                    buildHash = BuildConfig.BUILD_HASH,
                                    onAction = viewModel::onAction,
                                    openBluetoothSettings = {
                                        context.startActivity(
                                            Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
