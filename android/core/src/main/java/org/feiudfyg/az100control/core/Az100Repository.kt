// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.core

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothLeAudio
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class Az100Repository(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val parser = RaceParser()
    private data class PendingRequest(
        val deferred: CompletableDeferred<RaceFrame>,
        val expectedType: Int?,
    )

    private data class RelayTarget(val type: Int, val id: Int)

    private val pending = ConcurrentHashMap<Int, PendingRequest>()
    private val requestMutex = Mutex()
    private var transport: SppTransport? = null
    private var bluetoothDevice: BluetoothDevice? = null
    private var readerJob: Job? = null

    val state = kotlinx.coroutines.flow.MutableStateFlow(UiState())

    fun connect() {
        if (state.value.connecting || state.value.connected) return
        scope.launch {
            state.value = state.value.copy(connecting = true, error = null, message = null)
            try {
                val device = findDevice() ?: error(
                    "Pair EAH-AZ100 in Android Bluetooth settings first"
                )
                val newTransport = SppTransport(device)
                newTransport.connect()
                bluetoothDevice = device
                transport = newTransport
                parser.reset()
                state.value = state.value.copy(
                    connected = true,
                    connecting = false,
                    model = device.name ?: "EAH-AZ100",
                )
                readerJob = scope.launch { readLoop(newTransport) }
                refresh()
                enforceFixedSettings()
            } catch (t: Throwable) {
                runCatching { transport?.close() }
                transport = null
                val device = runCatching { findDevice() }.getOrNull()
                if (device != null && isLeAudioConnected(device)) {
                    bluetoothDevice = device
                    state.value = state.value.copy(
                        connected = false,
                        connecting = false,
                        leAudio = true,
                        error = null,
                        message = "LC3 is active; SPP may need a moment. Tap Connect to retry.",
                    )
                } else {
                    state.value = state.value.copy(
                        connected = false,
                        connecting = false,
                        error = t.message ?: "Unable to connect",
                    )
                }
            }
        }
    }

    fun disconnect() {
        readerJob?.cancel()
        readerJob = null
        runCatching { transport?.close() }
        transport = null
        state.value = state.value.copy(connected = false, connecting = false)
    }

    fun close() {
        disconnect()
        scope.cancel()
    }

    fun setDraftBands(bands: List<PeqBand>) {
        state.value = state.value.copy(bands = bands)
    }

    fun setDraftMasterGain(gain: Double) {
        state.value = state.value.copy(masterGain = gain)
    }

    fun clearMessages() {
        state.value = state.value.copy(message = null, error = null)
    }

    private suspend fun readLoop(t: SppTransport) {
        try {
            val input = t.input
            val buffer = ByteArray(8192)
            while (scope.isActive) {
                val count = input.read(buffer)
                if (count < 0) break
                parser.feed(buffer.copyOf(count)).forEach { frame ->
                    val request = pending[frame.id]
                    if (request != null &&
                        (request.expectedType == null || request.expectedType == frame.type)
                    ) {
                        pending.remove(frame.id, request)
                        request.deferred.complete(frame)
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            pending.values.forEach {
                it.deferred.completeExceptionally(IllegalStateException("SPP disconnected"))
            }
            pending.clear()
            if (transport === t) {
                transport = null
                state.value = state.value.copy(connected = false, connecting = false)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun findDevice(): BluetoothDevice? {
        val manager = context.getSystemService(BluetoothManager::class.java)
        val adapter = manager?.adapter ?: return null
        if (!adapter.isEnabled) error("Bluetooth is turned off")
        val bonded = adapter.bondedDevices
        return bonded.firstOrNull { it.name?.contains("EAH-AZ100", true) == true }
            ?: bonded.firstOrNull { it.name?.contains("Technics", true) == true }
            ?: bonded.singleOrNull()
    }

    private fun targetDevice(): BluetoothDevice? = bluetoothDevice ?: findDevice()

    private fun isLeAudioConnected(device: BluetoothDevice): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return false
        val ready = CountDownLatch(1)
        var proxy: BluetoothLeAudio? = null
        adapter.getProfileProxy(
            context,
            object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, service: BluetoothProfile) {
                    proxy = service as? BluetoothLeAudio
                    ready.countDown()
                }

                override fun onServiceDisconnected(profile: Int) {
                    ready.countDown()
                }
            },
            BluetoothProfile.LE_AUDIO,
        )
        if (!ready.await(2, TimeUnit.SECONDS)) return false
        val leAudio = proxy ?: return false
        return try {
            leAudio.getConnectionState(device) == BluetoothProfile.STATE_CONNECTED
        } finally {
            runCatching { adapter.closeProfileProxy(BluetoothProfile.LE_AUDIO, leAudio) }
        }
    }

    private fun isA2dpConnected(device: BluetoothDevice): Boolean {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return false
        val ready = CountDownLatch(1)
        var proxy: BluetoothA2dp? = null
        adapter.getProfileProxy(
            context,
            object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, service: BluetoothProfile) {
                    proxy = service as? BluetoothA2dp
                    ready.countDown()
                }

                override fun onServiceDisconnected(profile: Int) {
                    ready.countDown()
                }
            },
            BluetoothProfile.A2DP,
        )
        if (!ready.await(2, TimeUnit.SECONDS)) return false
        val a2dp = proxy ?: return false
        return try {
            a2dp.getConnectionState(device) == BluetoothProfile.STATE_CONNECTED
        } finally {
            runCatching { adapter.closeProfileProxy(BluetoothProfile.A2DP, a2dp) }
        }
    }

    private fun isLeAudioActive(device: BluetoothDevice): Boolean {
        val a2dp = isA2dpConnected(device)
        val le = if (a2dp) false else isLeAudioConnected(device)
        Log.d("AZ100Control", "profile active A2DP=$a2dp LE_AUDIO=$le")
        return le
    }

    private suspend fun waitFor(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            delay(1000)
        }
        return condition()
    }

    private suspend fun ensureSppConnected(timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            if (state.value.connected) return true
            if (!state.value.connecting) connect()
            while (SystemClock.elapsedRealtime() < deadline) {
                if (state.value.connected) return true
                if (!state.value.connecting) break
                delay(500)
            }
            if (state.value.connected) return true
            if (SystemClock.elapsedRealtime() >= deadline) return false
            delay(1000)
        }
    }

    private suspend fun requestLeAudio(enabled: Boolean): Boolean {
        val device = targetDevice() ?: return false
        if (runCatching { panaSet(90, byteArrayOf(if (enabled) 1 else 0)) }.isSuccess) {
            return true
        }
        return GattPana.setPana(
            context,
            device.address,
            90,
            byteArrayOf(if (enabled) 1 else 0),
        )
    }

    private suspend fun readLeAudioSetting(device: BluetoothDevice): Int? {
        val viaSpp = if (state.value.connected) {
            panaGet(89)?.firstOrNull()?.toInt()?.and(0xff)
        } else {
            null
        }
        if (viaSpp != null) return viaSpp
        return GattPana.getPana(context, device.address, 89)
    }

    internal suspend fun request(
        id: Int,
        payload: ByteArray = ByteArray(0),
        timeoutMillis: Long = 6000,
        expectedType: Int? = null,
    ): RaceFrame = requestMutex.withLock {
        val t = transport ?: error("Headset is not connected")
        val deferred = CompletableDeferred<RaceFrame>()
        val request = PendingRequest(deferred, expectedType)
        pending[id] = request
        try {
            t.output.write(raceFrame(id, payload))
            t.output.flush()
            withTimeout(timeoutMillis) { deferred.await() }
        } finally {
            pending.remove(id, request)
        }
    }

    private suspend fun refresh() {
        state.value = state.value.copy(busy = true)
        try {
            val agentIsRight = checkAgent()
            val leftVersion = readVersion(0)
            val rightVersion = readVersion(1)
            val battery0 = readBattery(0)
            val battery1 = readBattery(1)
            val leftBattery = if (agentIsRight) battery1 else battery0
            val rightBattery = if (agentIsRight) battery0 else battery1
            val outside = panaGet(10)
            val adaptive = panaGet(103)?.firstOrNull()?.toInt()?.and(0xff) == 1
            val multi = panaGet(50)?.firstOrNull()?.toInt()?.and(0xff) == 1
            val auto = panaGet(6)
            val wearing = panaGet(35)?.firstOrNull()?.toInt()?.and(0xff) != 0
            val safe = panaGet(92)?.firstOrNull()?.toInt()?.and(0xff) ?: 70
            val device = targetDevice()
            val le = device != null && isLeAudioActive(device)
            val a2dp = panaGet(16)?.firstOrNull()?.toInt()?.and(0xff) ?: 0x11
            val caseBattery = panaGet(64)?.firstOrNull()?.toInt()?.and(0xff) ?: -1
            val group = readPeqGroup()
            val sound = SoundMode.entries.firstOrNull { it.group == group } ?: SoundMode.ORIGINAL
            val mode = when (outside?.firstOrNull()?.toInt()?.and(0xff)) {
                1 -> NoiseMode.ANC
                2 -> NoiseMode.AMBIENT
                0 -> NoiseMode.OFF
                else -> state.value.noiseMode
            }
            val noiseLevel = outside?.getOrNull(1)?.toInt()?.and(0xff) ?: state.value.noiseLevel
            val ambientLevel = outside?.getOrNull(2)?.toInt()?.and(0xff) ?: state.value.ambientLevel
            Log.d(
                "AZ100Control",
                "refresh agentIsRight=$agentIsRight b0=$battery0 b1=$battery1 mapped L=$leftBattery R=$rightBattery le=$le a2dp=0x${a2dp.toString(16)}",
            )
            state.value = state.value.copy(
                versionLeft = leftVersion,
                versionRight = rightVersion,
                batteryLeft = leftBattery,
                batteryRight = rightBattery,
                caseBattery = caseBattery,
                noiseMode = mode,
                noiseLevel = noiseLevel,
                ambientLevel = ambientLevel,
                adaptiveAnc = adaptive,
                soundMode = sound,
                multipoint = multi,
                autoPowerOff = auto?.parseAutoPowerOff() ?: state.value.autoPowerOff,
                wearingDetection = wearing,
                safeMaxVolume = safe,
                leAudio = le,
                a2dpOption = a2dp,
                bands = if (sound.slot != null) loadBands(sound.slot) else state.value.bands,
            )
        } finally {
            state.value = state.value.copy(busy = false)
        }
    }

    private suspend fun checkAgent(): Boolean = runCatching {
        val frame = request(Race.CHECK_AGENT, expectedType = Race.RESPONSE)
        val right = (frame.data.firstOrNull()?.toInt()?.and(0xff) ?: 0) != 0
        Log.d(
            "AZ100Control",
            "checkAgent type=0x${frame.type.toString(16)} payload=${frame.payload.toHex()} data=${frame.data.toHex()} agentIsRight=$right",
        )
        right
    }.getOrDefault(false)

    private suspend fun readBattery(role: Int): Int = runCatching {
        val frame = request(
            Race.GET_BATTERY,
            byteArrayOf(role.toByte()),
            expectedType = Race.INDICATION,
        )
        val level = frame.data.getOrNull(1)?.toInt()?.and(0xff) ?: -1
        Log.d(
            "AZ100Control",
            "battery role=$role type=0x${frame.type.toString(16)} payload=${frame.payload.toHex()} data=${frame.data.toHex()} level=$level",
        )
        level
    }.getOrDefault(-1)

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    suspend fun refreshBattery() = runCatching {
        if (state.value.fota.running) return@runCatching
        val agentIsRight = checkAgent()
        val battery0 = readBattery(0)
        val battery1 = readBattery(1)
        state.value = state.value.copy(
            batteryLeft = if (agentIsRight) battery1 else battery0,
            batteryRight = if (agentIsRight) battery0 else battery1,
        )
    }

    private suspend fun readVersion(role: Int): String = runCatching {
        val frame = request(
            Race.GET_VERSION,
            byteArrayOf(role.toByte()),
            expectedType = Race.INDICATION,
        )
        val length = frame.data.getOrNull(1)?.toInt()?.and(0xff) ?: 0
        frame.data.copyOfRange(2, (2 + length).coerceAtMost(frame.data.size))
            .toString(Charsets.US_ASCII).trimEnd('\u0000')
    }.getOrDefault("")

    private suspend fun panaGet(id: Int): ByteArray? = runCatching {
        request(id).data
    }.getOrNull()

    private suspend fun panaSet(id: Int, payload: ByteArray) {
        request(id, payload)
    }

    private fun codecOption(mode: ConnectionMode): Byte = when (mode) {
        ConnectionMode.AAC -> 0x01
        ConnectionMode.LDAC -> 0x11
        ConnectionMode.SBC -> 0x00
        ConnectionMode.LC3 -> error("LC3 is not an A2DP option")
    }

    private suspend fun readPeqGroup(): Int = runCatching {
        val data = request(Race.PEQ_GET_GROUP, byteArrayOf(0, 0)).data
        data.getOrNull(2)?.toInt()?.and(0xff) ?: data.lastOrNull()?.toInt()?.and(0xff) ?: 0
    }.getOrDefault(0)

    private suspend fun setPeqGroup(group: Int) {
        request(Race.PEQ_SET_GROUP, byteArrayOf(0, 0, group.toByte()))
        state.value = state.value.copy(
            soundMode = SoundMode.entries.firstOrNull { it.group == group } ?: SoundMode.ORIGINAL
        )
    }

    internal suspend fun sendNoWait(id: Int, payload: ByteArray = ByteArray(0)) {
        val t = transport ?: error("Headset is not connected")
        requestMutex.withLock {
            t.output.write(raceFrame(id, payload))
            t.output.flush()
        }
    }

    internal suspend fun reconnectForFota() {
        val device = bluetoothDevice ?: error("No paired headset")
        runCatching { transport?.close() }
        transport = null
        readerJob?.cancel()
        readerJob = null
        delay(2500)
        val next = SppTransport(device)
        next.connect()
        transport = next
        parser.reset()
        readerJob = scope.launch { readLoop(next) }
        state.value = state.value.copy(connected = true, connecting = false)
    }

    suspend fun selectSoundMode(mode: SoundMode) {
        runCatching {
            mode.slot?.let { slot ->
                val loaded = loadBands(slot)
                if (loaded.isNotEmpty()) state.value = state.value.copy(bands = loaded)
            }
            setPeqGroup(mode.group)
            state.value = state.value.copy(soundMode = mode, message = mode.label)
        }.onFailure { state.value = state.value.copy(error = it.message) }
    }

    suspend fun setNoiseMode(mode: NoiseMode) = runCatching {
        val payload = byteArrayOf(
            when (mode) {
                NoiseMode.ANC -> 1
                NoiseMode.AMBIENT -> 2
                NoiseMode.OFF -> 0
            }.toByte(),
            state.value.noiseLevel.toByte(),
            state.value.ambientLevel.toByte(),
        )
        panaSet(11, payload)
        state.value = state.value.copy(noiseMode = mode)
    }.onFailure { state.value = state.value.copy(error = it.message) }.let { }

    suspend fun setAmbientLevel(level: Int) = runCatching {
        val clamped = level.coerceIn(0, 100)
        panaSet(
            11,
            byteArrayOf(
                (if (state.value.noiseMode == NoiseMode.ANC) 1 else 2).toByte(),
                state.value.noiseLevel.toByte(),
                clamped.toByte(),
            ),
        )
        state.value = state.value.copy(ambientLevel = clamped)
    }.onFailure { state.value = state.value.copy(error = it.message) }.let { }

    suspend fun setAdaptiveAnc(enabled: Boolean) = runCatching {
        panaSet(104, byteArrayOf((if (enabled) 1 else 0).toByte()))
        state.value = state.value.copy(adaptiveAnc = enabled)
    }.onFailure { state.value = state.value.copy(error = it.message) }.let { }

    suspend fun setMultipoint(enabled: Boolean) = runCatching {
        panaSet(51, byteArrayOf((if (enabled) 1 else 0).toByte()))
        state.value = state.value.copy(multipoint = enabled)
    }.onFailure { state.value = state.value.copy(error = it.message) }.let { }

    suspend fun setAutoPowerOff(minutes: Int) = runCatching {
        val value = minutes.coerceIn(0, 60)
        panaSet(7, byteArrayOf((if (value == 0) 0 else 1).toByte(), value.toByte()))
        state.value = state.value.copy(autoPowerOff = value)
    }.onFailure { state.value = state.value.copy(error = it.message) }.let { }

    suspend fun setWearingDetection(enabled: Boolean) = runCatching {
        panaSet(36, byteArrayOf((if (enabled) 1 else 0).toByte(), 0, 0))
        state.value = state.value.copy(wearingDetection = enabled)
    }.onFailure { state.value = state.value.copy(error = it.message) }.let { }

    suspend fun setSafeMaxVolume(value: Int) = runCatching {
        val clamped = value.coerceIn(20, 100)
        panaSet(93, byteArrayOf(clamped.toByte()))
        state.value = state.value.copy(safeMaxVolume = clamped)
    }.onFailure { state.value = state.value.copy(error = it.message) }.let { }

    private fun sendLeAudioControl(enabled: Boolean, repair: Boolean = false) {
        runCatching {
            context.sendBroadcast(
                Intent("org.feiudfyg.az100control.LE_AUDIO")
                    .setPackage("com.android.bluetooth")
                    .putExtra("enabled", enabled)
                    .putExtra("repair", repair),
            )
            Log.i("AZ100Control", "LE_AUDIO control enabled=$enabled repair=$repair")
        }.onFailure {
            Log.w("AZ100Control", "LE_AUDIO control failed: ${it.message}")
        }
    }

    suspend fun setConnectionMode(mode: ConnectionMode) = runCatching {
        if (state.value.busy) return@runCatching
        val device = targetDevice() ?: error("No paired headset")
        val currentlyLeAudio = isLeAudioActive(device)
        state.value = state.value.copy(
            busy = true,
            error = null,
            message = "Switching to ${mode.label}...",
        )
        if (mode == ConnectionMode.LC3) {
            if (currentlyLeAudio) {
                val connected = ensureSppConnected(10_000)
                state.value = state.value.copy(
                    connected = state.value.connected,
                    busy = false,
                    leAudio = true,
                    error = null,
                    message = if (connected) "LC3 active" else "Already using LC3",
                )
                return@runCatching
            }
            val leAudioSetting = readLeAudioSetting(device)
                ?: error("Connect to the headset first")
            if (leAudioSetting == 1) {
                Log.i(
                    "AZ100Control",
                    "LC3 switch: headset already prioritizes LE Audio; no PANA change or repair",
                )
                sendLeAudioControl(true, repair = false)
            } else {
                Log.i(
                    "AZ100Control",
                    "LC3 setup: headset LE Audio setting $leAudioSetting -> 1; one-time pairing reset",
                )
                if (!requestLeAudio(true)) {
                    error("Could not request LC3; connect to the headset first")
                }
                delay(6000)
                sendLeAudioControl(true, repair = true)
            }
            disconnect()
            if (!waitFor(60_000) {
                    isLeAudioConnected(device) && !isA2dpConnected(device)
                }
            ) {
                error(
                    "LC3 switch did not complete. If pairing is shown, confirm it and retry."
                )
            }
            val connected = ensureSppConnected(20_000)
            state.value = state.value.copy(
                connected = state.value.connected,
                connecting = false,
                leAudio = true,
                busy = false,
                error = null,
                message = if (connected) {
                    "LC3 active"
                } else {
                    "LC3 active; tap Connect to reopen the app link"
                },
            )
            return@runCatching
        }

        val option = codecOption(mode)
        if (currentlyLeAudio) {
            Log.i(
                "AZ100Control",
                "Classic switch: keeping headset LE Audio setting; no bond repair",
            )
            var written = if (state.value.connected) {
                runCatching { panaSet(17, byteArrayOf(option)) }.isSuccess
            } else {
                false
            }
            if (!written) {
                written = GattPana.sendPana(
                    context,
                    device.address,
                    listOf(17 to byteArrayOf(option)),
                    20_000,
                )
            }
            if (!written) {
                delay(3000)
                if (isLeAudioConnected(device) && !runCatching {
                        panaSet(17, byteArrayOf(option))
                    }.isSuccess
                ) {
                    error("Could not leave LC3; open Bluetooth settings and reconnect EAH-AZ100")
                }
            }
            delay(500)
            sendLeAudioControl(false, repair = false)
            disconnect()
            if (!waitFor(60_000) { isA2dpConnected(device) }) {
                error("Classic switch did not complete. Reconnect EAH-AZ100 and retry.")
            }
            state.value = state.value.copy(
                leAudio = false,
                a2dpOption = option.toInt() and 0xff,
            )
            val connected = ensureSppConnected(20_000)
            state.value = state.value.copy(
                connected = state.value.connected,
                connecting = false,
                busy = false,
                leAudio = false,
                a2dpOption = option.toInt() and 0xff,
                error = null,
                message = if (connected) {
                    "${mode.label} active"
                } else {
                    "${mode.label} active; tap Connect to reopen the app link"
                },
            )
            return@runCatching
        }

        if (!runCatching { panaSet(17, byteArrayOf(option)) }.isSuccess &&
            !GattPana.setPana(context, device.address, 17, byteArrayOf(option))
        ) {
            error("Could not change codec; connect to the headset first")
        }
        delay(2000)
        state.value = state.value.copy(
            busy = false,
            leAudio = false,
            a2dpOption = option.toInt() and 0xff,
            message = "${mode.label} requested",
        )
    }.onFailure {
        state.value = state.value.copy(busy = false, error = it.message)
    }.let { }

    suspend fun applyRealtime(bands: List<PeqBand>, masterGain: Double) = runCatching {
        state.value = state.value.copy(busy = true)
        val payload = PeqEngine.generatePayload(bands, masterGain)
        request(Race.PEQ_REALTIME, payload, 12000)
        state.value = state.value.copy(
            bands = bands,
            masterGain = masterGain,
            busy = false,
            message = "Realtime EQ applied",
        )
    }.onFailure {
        state.value = state.value.copy(busy = false, error = it.message)
    }.let { }

    suspend fun saveCustom(slot: Int, bands: List<PeqBand>, masterGain: Double) = runCatching {
        state.value = state.value.copy(busy = true)
        val coefKey = 0xE42B + slot
        val uiKey = 0xEEFF + slot
        val initialAgentRight = runCatching { checkAgent() }.getOrDefault(false)
        val oldAgentCoef = nvRead(coefKey)
        val oldAgentUi = nvRead(uiKey)
        val oldGroup = runCatching { readPeqGroup() }.getOrDefault(state.value.soundMode.group)
        val partner = runCatching { relayTarget() }.getOrNull()
        val oldPartnerCoef = partner?.let { relayNvRead(it, coefKey) }
        val oldPartnerUi = partner?.let { relayNvRead(it, uiKey) }
        val oldComplete = oldAgentCoef.size < 1000 && (oldPartnerCoef == null || oldPartnerCoef.size < 1000)
        val realtime = PeqEngine.generatePayload(bands, masterGain)
        val coef = PeqEngine.persistencePayload(realtime)
        val ui = PeqEngine.buildUiData(bands)
        Log.d(
            "AZ100Control",
            "saveCustom slot=$slot bands=${bands.size} coef=${coef.size} ui=${ui.size} partner=$partner initialRight=$initialAgentRight",
        )
        try {
            nvWrite(coefKey, coef)
            nvWrite(uiKey, ui)
            if (!readbackMatches(coef, nvRead(coefKey)) || !nvRead(uiKey).contentEquals(ui)) {
                error("Slot verification failed")
            }
            Log.d("AZ100Control", "saveCustom agent ok")
            if (partner != null) {
                if (coef.size > 1000) {
                    roleSwitch()
                    nvWrite(coefKey, coef)
                    nvWrite(uiKey, ui)
                    if (!readbackMatches(coef, nvRead(coefKey)) ||
                        !nvRead(uiKey).contentEquals(ui)
                    ) {
                        error("Partner slot verification failed")
                    }
                    Log.d("AZ100Control", "saveCustom partner direct ok")
                    roleSwitch()
                    delay(3000)
                    val backAgent = readbackMatches(coef, nvRead(coefKey)) &&
                        nvRead(uiKey).contentEquals(ui)
                    Log.d("AZ100Control", "saveCustom back relayTarget=${runCatching { relayTarget() }.getOrNull()}")
                    val backPartnerCoef = relayNvRead(partner, coefKey)
                    val backPartnerUi = relayNvRead(partner, uiKey)
                    val backPartner = readbackMatches(coef, backPartnerCoef) &&
                        backPartnerUi.contentEquals(ui)
                    Log.d(
                        "AZ100Control",
                        "saveCustom back agentOk=$backAgent partnerOk=$backPartner pcoef=${backPartnerCoef.size} pui=${backPartnerUi.size}",
                    )
                    if (!backAgent || !backPartner) {
                        error("Slot verification failed")
                    }
                } else {
                    relayNvWrite(partner, coefKey, coef)
                    relayNvWrite(partner, uiKey, ui)
                    if (!readbackMatches(coef, relayNvRead(partner, coefKey)) ||
                        !relayNvRead(partner, uiKey).contentEquals(ui)
                    ) {
                        error("Partner slot verification failed")
                    }
                }
            }
            val mode = SoundMode.entries.first { it.slot == slot }
            setPeqGroup(SoundMode.ORIGINAL.group)
            delay(250)
            setPeqGroup(mode.group)
            delay(350)
            state.value = state.value.copy(
                bands = bands,
                masterGain = masterGain,
                soundMode = mode,
                busy = false,
                message = "Saved to ${mode.label}",
            )
        } catch (t: Throwable) {
            if (oldComplete) {
                runCatching {
                    restoreSlot(
                        coefKey, uiKey,
                        oldAgentCoef, oldAgentUi,
                        oldPartnerCoef, oldPartnerUi,
                        partner, initialAgentRight,
                    )
                }
            }
            runCatching {
                setPeqGroup(SoundMode.ORIGINAL.group)
                delay(250)
                setPeqGroup(oldGroup)
            }
            error(
                if (oldComplete) "Slot verification failed; previous slot restored"
                else "Slot verification failed"
            )
        }
    }.onFailure {
        state.value = state.value.copy(busy = false, error = it.message)
    }.let { }

    suspend fun resetToOriginal() = selectSoundMode(SoundMode.ORIGINAL)

    private suspend fun reconnectForRoleSwitch() {
        val device = bluetoothDevice ?: error("No paired headset")
        runCatching { transport?.close() }
        transport = null
        readerJob?.cancel()
        readerJob = null
        delay(2000)
        var last: Throwable? = null
        repeat(4) {
            try {
                val next = SppTransport(device)
                next.connect()
                transport = next
                parser.reset()
                readerJob = scope.launch { readLoop(next) }
                state.value = state.value.copy(connected = true, connecting = false)
                return
            } catch (t: Throwable) {
                last = t
                delay(1200)
            }
        }
        throw last ?: IllegalStateException("Unable to reconnect after role switch")
    }

    private suspend fun roleSwitch() {
        val before = checkAgent()
        runCatching {
            request(
                Race.ROLE_SWITCH,
                ByteArray(0),
                timeoutMillis = 15000,
                expectedType = Race.INDICATION,
            )
        }
        reconnectForRoleSwitch()
        val after = checkAgent()
        check(after != before) { "Role switch failed" }
    }

    private suspend fun restoreSlot(
        coefKey: Int,
        uiKey: Int,
        oldAgentCoef: ByteArray,
        oldAgentUi: ByteArray,
        oldPartnerCoef: ByteArray?,
        oldPartnerUi: ByteArray?,
        partner: RelayTarget?,
        initialAgentRight: Boolean,
    ) {
        if (!state.value.connected) {
            runCatching { reconnectForRoleSwitch() }
        }
        if (!state.value.connected) error("Headset disconnected")
        val currentRight = checkAgent()
        if (currentRight == initialAgentRight) {
            nvWrite(coefKey, oldAgentCoef)
            nvWrite(uiKey, oldAgentUi)
            if (partner != null) {
                oldPartnerCoef?.let { relayNvWrite(partner, coefKey, it) }
                oldPartnerUi?.let { relayNvWrite(partner, uiKey, it) }
            }
        } else {
            oldPartnerCoef?.let { nvWrite(coefKey, it) }
            oldPartnerUi?.let { nvWrite(uiKey, it) }
            roleSwitch()
            nvWrite(coefKey, oldAgentCoef)
            nvWrite(uiKey, oldAgentUi)
        }
    }

    private suspend fun nvRead(key: Int): ByteArray = runCatching {
        val frame = request(
            Race.NVDM_READ,
            byteArrayOf((key and 0xff).toByte(), ((key ushr 8) and 0xff).toByte(), 0xE8.toByte(), 0x03.toByte()),
        )
        val length = frame.payload.let {
            if (it.size < 2) 0 else (it[0].toInt() and 0xff) or ((it[1].toInt() and 0xff) shl 8)
        }
        frame.payload.copyOfRange(2, (2 + length).coerceAtMost(frame.payload.size))
    }.getOrDefault(ByteArray(0))

    private fun readbackMatches(expected: ByteArray, actual: ByteArray): Boolean {
        val length = minOf(expected.size, 1000)
        if (actual.size != length) return false
        for (i in 0 until length) {
            if (actual[i] != expected[i]) return false
        }
        return true
    }

    private suspend fun nvWrite(key: Int, value: ByteArray) {
        val payload = byteArrayOf(
            (key and 0xff).toByte(),
            ((key ushr 8) and 0xff).toByte(),
        ) + value
        val frame = request(Race.NVDM_WRITE, payload, 10000)
        check(frame.status == null || frame.status == 0) {
            "NVDM write 0x${key.toString(16)} failed"
        }
    }

    private suspend fun relayTarget(): RelayTarget? {
        val payload = request(Race.GET_RELAY_TARGET, ByteArray(0), 5000).payload
        var offset = 0
        while (offset + 1 < payload.size) {
            val type = payload[offset].toInt() and 0xff
            val id = payload[offset + 1].toInt() and 0xff
            if (type == 5) return RelayTarget(type, id)
            offset += 2
        }
        return null
    }

    private suspend fun relayNvRead(target: RelayTarget, key: Int): ByteArray {
        val payload = byteArrayOf(
            (key and 0xff).toByte(),
            ((key ushr 8) and 0xff).toByte(),
            0xE8.toByte(),
            0x03.toByte(),
        )
        val inner = relayCall(target, Race.NVDM_READ, payload)
        check(inner.size >= 8) { "Invalid relay NVDM read response" }
        val length = (inner[6].toInt() and 0xff) or ((inner[7].toInt() and 0xff) shl 8)
        return inner.copyOfRange(8, (8 + length).coerceAtMost(inner.size))
    }

    private suspend fun relayNvWrite(target: RelayTarget, key: Int, value: ByteArray) {
        val payload = byteArrayOf(
            (key and 0xff).toByte(),
            ((key ushr 8) and 0xff).toByte(),
        ) + value
        val inner = relayCall(target, Race.NVDM_WRITE, payload)
        val status = inner.getOrNull(6)?.toInt()?.and(0xff)
        check(status == null || status == 0) {
            "Partner NVDM write 0x${key.toString(16)} failed"
        }
    }

    private suspend fun relayCall(
        target: RelayTarget,
        id: Int,
        payload: ByteArray,
        timeoutMillis: Long = 10000,
    ): ByteArray {
        val outerPayload =
            byteArrayOf(target.type.toByte(), target.id.toByte()) +
                raceFrame(id, payload, response = true)
        val frame = request(
            Race.RELAY,
            outerPayload,
            timeoutMillis,
            expectedType = Race.INDICATION,
        )
        check(frame.payload.size >= 2) { "Invalid relay response" }
        return frame.payload.copyOfRange(2, frame.payload.size)
    }

    private suspend fun loadBands(slot: Int): List<PeqBand> = runCatching {
        PeqEngine.parseUiData(nvRead(0xEEFF + slot))
    }.getOrDefault(emptyList())

    private suspend fun enforceFixedSettings() {
        runCatching {
            if (panaGet(4)?.firstOrNull()?.toInt()?.and(0xff) != 0) {
                panaSet(5, byteArrayOf(0))
            }
            if (panaGet(8)?.firstOrNull()?.toInt()?.and(0xff) != 0xff) {
                panaSet(9, byteArrayOf(0xff.toByte()))
            }
            if (panaGet(23)?.firstOrNull()?.toInt()?.and(0xff) != 0) {
                panaSet(24, byteArrayOf(0))
            }
            if (panaGet(99)?.firstOrNull()?.toInt()?.and(0xff) != 0) {
                panaSet(100, byteArrayOf(0))
            }
        }
    }

    private fun ByteArray.parseAutoPowerOff(): Int {
        if (isEmpty()) return 30
        val mode = this[0].toInt() and 0xff
        if (mode == 0) return 0
        if (size >= 2) {
            val minutes = this[1].toInt() and 0xff
            if (minutes in listOf(5, 10, 30, 60)) return minutes
        }
        return if (mode in listOf(5, 10, 30, 60)) mode else 30
    }
}

enum class ConnectionMode(val label: String) {
    AAC("AAC"),
    LDAC("LDAC"),
    SBC("SBC"),
    LC3("LC3"),
}
