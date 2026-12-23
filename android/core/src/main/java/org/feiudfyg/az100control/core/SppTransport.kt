// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.core

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

@SuppressLint("MissingPermission")
class SppTransport(private val device: BluetoothDevice) {
    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("00000000-0000-0000-0099-AABBCCDDEEFF")
    }

    private var socket: BluetoothSocket? = null

    val input: InputStream
        get() = socket?.inputStream ?: error("SPP socket is not connected")

    val output: OutputStream
        get() = socket?.outputStream ?: error("SPP socket is not connected")

    fun connect() {
        val primary = device.createRfcommSocketToServiceRecord(SERVICE_UUID)
        socket = try {
            primary.connect()
            primary
        } catch (first: Exception) {
            runCatching { primary.close() }
            val fallback = device.javaClass
                .getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                .invoke(device, 1) as BluetoothSocket
            fallback.connect()
            fallback
        }
    }

    fun close() {
        runCatching { socket?.close() }
        socket = null
    }
}
