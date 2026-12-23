// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.core

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.util.Log
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@SuppressLint("MissingPermission")
object GattPana {
    private val SERVICE: UUID = UUID.fromString("5052494D-2DAB-0341-6972-6F6861424C45")
    private val TX: UUID = UUID.fromString("43484152-2DAB-3241-6972-6F6861424C45")
    private val RX: UUID = UUID.fromString("43484152-2DAB-3141-6972-6F6861424C45")
    private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    fun setPana(
        context: Context,
        address: String,
        id: Int,
        payload: ByteArray,
        timeoutMs: Long = 12000,
    ): Boolean = sendPana(
        context,
        address,
        listOf(id to payload),
        timeoutMs,
    )

    fun getPana(
        context: Context,
        address: String,
        id: Int,
        timeoutMs: Long = 12000,
    ): Int? {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return null
        if (!adapter.isEnabled) return null
        val device = adapter.getRemoteDevice(address)
        val done = CountDownLatch(1)
        val result = AtomicInteger(-1)
        val parser = RaceParser()
        var txCharacteristic: BluetoothGattCharacteristic? = null

        fun writeGet(gatt: BluetoothGatt, tx: BluetoothGattCharacteristic) {
            tx.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            tx.value = raceFrame(id)
            if (!gatt.writeCharacteristic(tx)) done.countDown()
        }

        fun handleChanged(
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray?,
        ) {
            if (characteristic.uuid != RX || value == null) return
            parser.feed(value).forEach { frame ->
                if (frame.id == id && frame.type != Race.CMD && frame.type != Race.CMD_NO_RESPONSE) {
                    result.set(frame.data.firstOrNull()?.toInt()?.and(0xff) ?: -1)
                    done.countDown()
                }
            }
        }

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(
                gatt: BluetoothGatt,
                status: Int,
                newState: Int,
            ) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    gatt.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    done.countDown()
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    done.countDown()
                    return
                }
                val service = gatt.getService(SERVICE)
                val tx = service?.getCharacteristic(TX)
                val rx = service?.getCharacteristic(RX)
                if (tx == null || rx == null) {
                    done.countDown()
                    return
                }
                txCharacteristic = tx
                gatt.setCharacteristicNotification(rx, true)
                val descriptor = rx.getDescriptor(CCCD)
                if (descriptor != null) {
                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    gatt.writeDescriptor(descriptor)
                } else {
                    writeGet(gatt, tx)
                }
            }

            override fun onDescriptorWrite(
                gatt: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int,
            ) {
                val tx = txCharacteristic
                if (tx == null) {
                    done.countDown()
                } else {
                    writeGet(gatt, tx)
                }
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
            ) {
                handleChanged(characteristic, value)
            }

            @Deprecated("Deprecated in Java")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
            ) {
                handleChanged(characteristic, characteristic.value)
            }
        }

        val gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: return null
        return try {
            val completed = done.await(timeoutMs, TimeUnit.MILLISECONDS)
            val value = result.get()
            Log.i(
                "AZ100Control",
                "GATT PANA GET id=$id completed=$completed value=$value",
            )
            if (completed && value >= 0) value else null
        } catch (t: Throwable) {
            Log.w("AZ100Control", "GATT PANA GET failed: ${t.message}")
            null
        } finally {
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }
    }

    fun sendPana(
        context: Context,
        address: String,
        commands: List<Pair<Int, ByteArray>>,
        timeoutMs: Long = 20000,
    ): Boolean {
        if (commands.isEmpty()) return true
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return false
        if (!adapter.isEnabled) return false
        val device = adapter.getRemoteDevice(address)
        val done = CountDownLatch(1)
        val written = AtomicBoolean(false)
        val nextIndex = AtomicInteger(0)
        var txCharacteristic: BluetoothGattCharacteristic? = null

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(
                gatt: BluetoothGatt,
                status: Int,
                newState: Int,
            ) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    gatt.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    done.countDown()
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    done.countDown()
                    return
                }
                val service = gatt.getService(SERVICE)
                val tx = service?.getCharacteristic(TX)
                val rx = service?.getCharacteristic(RX)
                if (tx == null || rx == null) {
                    done.countDown()
                    return
                }
                txCharacteristic = tx
                gatt.setCharacteristicNotification(rx, true)
                val descriptor = rx.getDescriptor(CCCD)
                if (descriptor != null) {
                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    gatt.writeDescriptor(descriptor)
                } else {
                    writeNext(gatt, tx, commands, nextIndex, done, written)
                }
            }

            override fun onDescriptorWrite(
                gatt: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int,
            ) {
                val tx = txCharacteristic
                if (tx == null) {
                    done.countDown()
                } else {
                    writeNext(gatt, tx, commands, nextIndex, done, written)
                }
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int,
            ) {
                if (status != BluetoothGatt.GATT_SUCCESS || characteristic.uuid != TX) {
                    done.countDown()
                    return
                }
                val tx = txCharacteristic
                if (tx == null) {
                    done.countDown()
                } else {
                    writeNext(gatt, tx, commands, nextIndex, done, written)
                }
            }
        }

        val gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: return false
        return try {
            val completed = done.await(timeoutMs, TimeUnit.MILLISECONDS)
            Log.i(
                "AZ100Control",
                "GATT PANA commands=${commands.size} completed=$completed written=${written.get()}",
            )
            written.get()
        } catch (t: Throwable) {
            Log.w("AZ100Control", "GATT PANA failed: ${t.message}")
            false
        } finally {
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }
    }

    private fun writeNext(
        gatt: BluetoothGatt,
        tx: BluetoothGattCharacteristic,
        commands: List<Pair<Int, ByteArray>>,
        nextIndex: AtomicInteger,
        done: CountDownLatch,
        written: AtomicBoolean,
    ) {
        val index = nextIndex.getAndIncrement()
        if (index >= commands.size) {
            written.set(true)
            done.countDown()
            return
        }
        val (id, payload) = commands[index]
        tx.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        tx.value = raceFrame(id, payload)
        if (!gatt.writeCharacteristic(tx)) {
            done.countDown()
        }
    }
}
