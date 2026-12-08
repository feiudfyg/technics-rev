package dev.local.az100control

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryFull
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Equalizer
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            Az100Theme {
                PermissionGate(viewModel)
            }
        }
    }
}

@Composable
private fun PermissionGate(viewModel: MainViewModel) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { result ->
        granted = result
        if (result) viewModel.connect()
    }

    LaunchedEffect(granted) {
        if (granted) viewModel.connect()
    }

    if (granted) {
        AppContent(viewModel)
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Outlined.Bluetooth, contentDescription = null)
            Spacer(Modifier.height(16.dp))
            Text("Bluetooth access is required", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text(
                "Pair EAH-AZ100 in Android Bluetooth settings, then allow access here. " +
                    "The app only talks to the already-paired headset.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(20.dp))
            Button(onClick = { launcher.launch(Manifest.permission.BLUETOOTH_CONNECT) }) {
                Text("Allow Bluetooth")
            }
        }
    }
}

@Composable
private fun AppContent(viewModel: MainViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(state.message, state.error) {
        val text = state.error ?: state.message
        if (text != null) {
            snackbar.showSnackbar(text)
            viewModel.clearMessages()
        }
    }
    LaunchedEffect(state.connected) {
        if (!state.connected) return@LaunchedEffect
        while (true) {
            viewModel.refreshBattery()
            delay(60_000)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("AZ100 Control") },
                actions = {
                    if (state.connected) {
                        TextButton(onClick = viewModel::disconnect) { Text("Disconnect") }
                    } else {
                        TextButton(onClick = viewModel::connect) { Text("Connect") }
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                val tabs = listOf(
                    "Home" to Icons.Outlined.Home,
                    "Sound" to Icons.Outlined.Equalizer,
                    "Updates" to Icons.Outlined.Download,
                    "Settings" to Icons.Outlined.Settings,
                )
                tabs.forEachIndexed { index, (label, icon) ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = { viewModel.selectTab(index) },
                        icon = { Icon(icon, contentDescription = label) },
                        label = { Text(label) },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (selectedTab) {
                0 -> HomeScreen(state, viewModel)
                1 -> SoundScreen(state, viewModel)
                2 -> UpdatesScreen(state, viewModel)
                else -> SettingsScreen(
                    state,
                    viewModel,
                    openBluetoothSettings = {
                        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    },
                )
            }
        }
    }
}

@Composable
private fun HomeScreen(state: UiState, viewModel: MainViewModel) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item { ConnectionCard(state, viewModel) }
        item { BatteryCard(state) }
        item { NoiseCard(state, viewModel) }
        item { SoundCard(state, viewModel) }
        item { LinkCard(state, viewModel) }
    }
}

@Composable
private fun FirmwareWarningCard(state: UiState, viewModel: MainViewModel) {
    var confirm by remember { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Warning, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Firmware 1.030 required for custom EQ", style = MaterialTheme.typography.titleMedium)
            }
            Text(
                "You can view the parametric EQ, but applying or saving custom bands requires " +
                    "firmware 1.030. Other features are unaffected. " +
                    "Current: L ${state.versionLeft.ifBlank { "—" }} · R ${state.versionRight.ifBlank { "—" }}.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(
                onClick = { confirm = true },
                enabled = !state.fota.running && !state.busy,
            ) {
                Text("Downgrade to 1.030")
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Downgrade firmware to 1.030?") },
            text = {
                Text(
                    "The app will download the official EAH-AZ100 1.030 package, " +
                        "then downgrade both earbuds. Keep them out of the case, above 70%, " +
                        "and do not disconnect during the transfer."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirm = false
                        viewModel.startUpdate(PanasonicClient.firmware103)
                        viewModel.selectTab(2)
                    },
                ) { Text("Download & downgrade") }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun ConnectionCard(state: UiState, viewModel: MainViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Bluetooth, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(state.model, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.weight(1f))
                AssistChip(
                    onClick = { if (!state.connected) viewModel.connect() },
                    label = {
                        Text(
                            when {
                                state.connecting -> "Connecting"
                                state.connected -> "Connected"
                                else -> "Disconnected"
                            }
                        )
                    },
                )
            }
            if (state.connected) {
                Text(
                    "L: ${state.versionLeft.ifBlank { "—" }}   R: ${state.versionRight.ifBlank { "—" }}",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                Text(
                    "Pair the headset in system Bluetooth first. This app never adds a new device.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (state.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun BatteryCard(state: UiState) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.BatteryFull, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Battery", style = MaterialTheme.typography.titleMedium)
            }
            BatteryLine("Left", state.batteryLeft)
            BatteryLine("Right", state.batteryRight)
            if (state.caseBattery >= 0) BatteryLine("Case", state.caseBattery)
        }
    }
}

@Composable
private fun BatteryLine(label: String, value: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.width(48.dp), style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(
            progress = { if (value < 0) 0f else value / 100f },
            modifier = Modifier.weight(1f).height(8.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(if (value < 0) "—" else "$value%", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun NoiseCard(state: UiState, viewModel: MainViewModel) {
    var ambient by remember(state.ambientLevel) { mutableFloatStateOf(state.ambientLevel.toFloat()) }
    var ambientDragging by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Noise control", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NoiseMode.entries.forEach { mode ->
                    FilterChip(
                        selected = state.noiseMode == mode,
                        onClick = { viewModel.setNoiseMode(mode) },
                        label = {
                            Text(
                                when (mode) {
                                    NoiseMode.ANC -> "ANC"
                                    NoiseMode.AMBIENT -> "Ambient"
                                    NoiseMode.OFF -> "Off"
                                }
                            )
                        },
                    )
                }
            }
            SettingSwitch("Adaptive ANC", state.adaptiveAnc) { viewModel.setAdaptiveAnc(it) }
            if (state.noiseMode == NoiseMode.AMBIENT) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Ambient level", style = MaterialTheme.typography.bodyMedium)
                    if (ambientDragging) {
                        Text("${ambient.roundToInt()}%", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                androidx.compose.material3.Slider(
                    value = ambient,
                    onValueChange = {
                        ambient = it
                        ambientDragging = true
                    },
                    onValueChangeFinished = {
                        ambientDragging = false
                        viewModel.setAmbientLevel(ambient.roundToInt())
                    },
                    valueRange = 0f..100f,
                    enabled = state.connected,
                )
            }
        }
    }
}

@Composable
private fun SoundCard(state: UiState, viewModel: MainViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Sound mode", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SoundMode.entries.forEach { mode ->
                    FilterChip(
                        selected = state.soundMode == mode,
                        onClick = { viewModel.selectSoundMode(mode) },
                        label = { Text(if (mode == SoundMode.FLAT) "Flat" else "C${mode.slot}") },
                    )
                }
            }
            Text(
                "Flat plus three editable parametric 10-band profiles. " +
                    "Edit them on the Sound tab.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(onClick = { viewModel.selectTab(1) }) {
                Text("Edit custom EQ")
            }
        }
    }
}

@Composable
private fun LinkCard(state: UiState, viewModel: MainViewModel) {
    val current = when {
        state.leAudio -> ConnectionMode.LE_AUDIO
        state.a2dpOption and 0x10 != 0 -> ConnectionMode.LDAC
        else -> ConnectionMode.AAC
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Connection", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ConnectionMode.entries.forEach { mode ->
                    FilterChip(
                        selected = current == mode,
                        onClick = { viewModel.setConnectionMode(mode) },
                        label = { Text(mode.label) },
                    )
                }
            }
            Text(
                "The phone chooses the final A2DP codec. LE Audio also depends on system " +
                    "support and may reconnect the link.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun SoundScreen(state: UiState, viewModel: MainViewModel) {
    val slot = state.soundMode.slot
    val eqWritable = !firmwareNeedsUpdate(state)
    if (slot == null) {
        Column(
            Modifier.fillMaxSize().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (firmwareNeedsUpdate(state)) {
                FirmwareWarningCard(state, viewModel)
            }
            Text("Choose a custom profile to edit", style = MaterialTheme.typography.titleLarge)
            SoundMode.entries.filter { it.slot != null }.forEach { mode ->
                OutlinedButton(
                    onClick = { viewModel.selectSoundMode(mode) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(mode.label) }
            }
        }
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (firmwareNeedsUpdate(state)) {
            item { FirmwareWarningCard(state, viewModel) }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Parametric EQ", style = MaterialTheme.typography.titleLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SoundMode.entries.forEach { mode ->
                        FilterChip(
                            selected = state.soundMode == mode,
                            onClick = { viewModel.selectSoundMode(mode) },
                            label = { Text(if (mode == SoundMode.FLAT) "Flat" else "C${mode.slot}") },
                        )
                    }
                }
                Text(
                    "10 bands, each with frequency, gain, Q and filter type. " +
                        "Apply is volatile; Save writes the selected custom slot.",
                    style = MaterialTheme.typography.bodySmall,
                )
                NumberField("Master gain (dB)", state.masterGain, -24.0, 6.0) {
                    viewModel.setDraftMasterGain(it)
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Response preview", style = MaterialTheme.typography.titleSmall)
                    EqCurvePreview(state.bands, state.masterGain)
                }
            }
        }
        itemsIndexed(state.bands) { index, band ->
            BandCard(index, band) { updated ->
                viewModel.setDraftBands(state.bands.toMutableList().also { it[index] = updated })
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { viewModel.applyRealtime(state.bands, state.masterGain) },
                    enabled = state.connected && !state.busy && eqWritable,
                ) { Text("Apply") }
                Button(
                    onClick = { viewModel.saveCustom(slot, state.bands, state.masterGain) },
                    enabled = state.connected && !state.busy && eqWritable,
                ) { Text("Save C$slot") }
                OutlinedButton(onClick = viewModel::resetToFlat) { Text("Flat") }
            }
        }
    }
}

@Composable
private fun BandCard(index: Int, band: PeqBand, onChange: (PeqBand) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Band ${index + 1}", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.weight(1f))
                TypePicker(band.type) { onChange(band.copy(type = it)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("Hz", band.freq, 20.0, 20000.0, Modifier.weight(1f)) {
                    onChange(band.copy(freq = it))
                }
                NumberField("Gain", band.gain, -12.0, 12.0, Modifier.weight(1f)) {
                    onChange(band.copy(gain = it))
                }
                NumberField("Q", band.q, 0.1, 10.0, Modifier.weight(1f)) {
                    onChange(band.copy(q = it))
                }
            }
        }
    }
}

@Composable
private fun TypePicker(type: Int, onChange: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text(bandTypeName(type)) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            listOf(2 to "Peaking", 3 to "Low shelf", 4 to "High shelf").forEach { (value, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        expanded = false
                        onChange(value)
                    },
                )
            }
        }
    }
}

@Composable
private fun NumberField(
    label: String,
    value: Double,
    min: Double,
    max: Double,
    modifier: Modifier = Modifier,
    onChange: (Double) -> Unit,
) {
    var text by remember(value) { mutableStateOf(formatNumber(value)) }
    var focused by remember { mutableStateOf(false) }

    fun commit() {
        val parsed = text.toDoubleOrNull() ?: value
        val clamped = parsed.coerceIn(min, max)
        text = formatNumber(clamped)
        if (clamped != value) onChange(clamped)
    }

    OutlinedTextField(
        value = text,
        onValueChange = { next ->
            if (next.isEmpty() ||
                next == "-" ||
                next == "." ||
                next == "-." ||
                next.toDoubleOrNull() != null
            ) {
                text = next
                next.toDoubleOrNull()?.let {
                    when {
                        it > max -> {
                            text = formatNumber(max)
                            onChange(max)
                        }
                        it in min..max -> onChange(it)
                    }
                }
            }
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier.onFocusChanged { state ->
            if (focused && !state.isFocused) commit()
            focused = state.isFocused
        },
    )
}

private fun formatNumber(value: Double): String =
    if (value == value.toInt().toDouble()) value.toInt().toString()
    else String.format(java.util.Locale.US, "%.2f", value)

private fun updateActionLabel(packageInfo: UpdatePackage, state: UiState): String {
    val both103 = state.versionLeft.contains("1.030") && state.versionRight.contains("1.030")
    val both104 = state.versionLeft.contains("1.040") && state.versionRight.contains("1.040")
    return when (packageInfo.kind) {
        UpdateKind.FIRMWARE_104 ->
            if (both104) "Reinstall 1.040" else "Upgrade to 1.040"
        UpdateKind.FIRMWARE_103 ->
            if (both103) "Reinstall 1.030" else "Downgrade to 1.030"
        UpdateKind.VOICE_JA -> "Download & flash voice"
    }
}

@Composable
private fun UpdatesScreen(state: UiState, viewModel: MainViewModel) {
    var pending by remember { mutableStateOf<UpdatePackage?>(null) }
    val busy = state.fota.running
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Official updates", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Downloads come from Panasonic's update server and are checked against the published size, CRC32 and SHA-256.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "Keep both earbuds out of the case, above 70%, and close other Bluetooth audio apps. Do not disconnect during the transfer.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        items(
            listOf(
                PanasonicClient.firmware104,
                PanasonicClient.firmware103,
                PanasonicClient.voiceJa,
            )
        ) { packageInfo ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(packageInfo.kind.displayName, style = MaterialTheme.typography.titleMedium)
                    Text(
                        when (packageInfo.kind) {
                            UpdateKind.FIRMWARE_104 ->
                                "Newer stock firmware with stronger security. Custom 10-band EQ writes require 1.030."
                            UpdateKind.FIRMWARE_103 ->
                                "Stock firmware used for custom 10-band EQ."
                            UpdateKind.VOICE_JA ->
                                "Japanese voice-guidance package for EAH-AZ100."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "${packageInfo.size / 1024} KiB · ${packageInfo.fileSha256.take(12)}…",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(
                        onClick = { pending = packageInfo },
                        enabled = state.connected && !busy,
                    ) {
                        Text(updateActionLabel(packageInfo, state))
                    }
                }
            }
        }
        if (state.fota.running || state.fota.error != null || state.fota.completed) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(state.fota.phase.ifBlank { "Update" })
                        if (state.fota.running) {
                            LinearProgressIndicator(
                                progress = { state.fota.progress.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text("${(state.fota.progress * 100).toInt()}%")
                        }
                        state.fota.error?.let {
                            Text(it, color = MaterialTheme.colorScheme.error)
                        }
                        if (state.fota.completed) {
                            Text("The headset is rebooting. Reconnect after it appears in Bluetooth.")
                        }
                    }
                }
            }
        }
    }

    pending?.let { packageInfo ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = {
                Text(
                    when (packageInfo.kind) {
                        UpdateKind.FIRMWARE_104 -> "Upgrade firmware to 1.040?"
                        UpdateKind.FIRMWARE_103 -> "Downgrade firmware to 1.030?"
                        UpdateKind.VOICE_JA -> "Flash Japanese voice guidance?"
                    }
                )
            },
            text = {
                Text(
                    "This writes the official package to the headset and then commits it. " +
                        "A failed or interrupted transfer can leave the headset unusable. Continue only if both earbuds are above 70%."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pending = null
                        viewModel.startUpdate(packageInfo)
                    }
                ) { Text("Flash") }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun SettingsScreen(
    state: UiState,
    viewModel: MainViewModel,
    openBluetoothSettings: () -> Unit,
) {
    var safeVolume by remember(state.safeMaxVolume) {
        mutableFloatStateOf(state.safeMaxVolume.toFloat())
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Headset", style = MaterialTheme.typography.titleMedium)
                Text("${state.model} · ${state.versionLeft.ifBlank { "—" }}")
                Text(
                    "Battery L ${state.batteryLeft.coerceAtLeast(0)}% · " +
                        "R ${state.batteryRight.coerceAtLeast(0)}%",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(onClick = openBluetoothSettings) {
                    Text("Open system Bluetooth settings")
                }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Features", style = MaterialTheme.typography.titleMedium)
                SettingSwitch("Multipoint", state.multipoint) { viewModel.setMultipoint(it) }
                SettingSwitch("Wearing detection", state.wearingDetection) {
                    viewModel.setWearingDetection(it)
                }
                SettingSwitch("LED", state.ledEnabled) { viewModel.setLed(it) }
                Divider(Modifier.padding(vertical = 6.dp))
                Text("Auto power off", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0, 5, 10, 30, 60).forEach { minutes ->
                        FilterChip(
                            selected = state.autoPowerOff == minutes,
                            onClick = { viewModel.setAutoPowerOff(minutes) },
                            label = { Text(if (minutes == 0) "Never" else "${minutes}m") },
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Safe maximum volume", style = MaterialTheme.typography.bodyMedium)
                    Text("${safeVolume.roundToInt()}%", style = MaterialTheme.typography.bodyMedium)
                }
                androidx.compose.material3.Slider(
                    value = safeVolume,
                    onValueChange = { safeVolume = it },
                    onValueChangeFinished = { viewModel.setSafeMaxVolume(safeVolume.roundToInt()) },
                    valueRange = 20f..100f,
                )
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Fixed behaviour", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Japanese voice prompts. Touch customisation, voice assistant and " +
                        "spatial audio are kept off.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
