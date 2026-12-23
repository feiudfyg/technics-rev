// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 feiudfyg

package org.feiudfyg.az100control.core

import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.ceil

class FotaUpdater(private val repository: Az100Repository) {
    data class Partition(
        val storage: Int,
        val agentAddress: Int,
        val agentLength: Int,
        val partnerAddress: Int,
        val partnerLength: Int,
    )

    suspend fun flash(file: File, onProgress: (String, Float) -> Unit) {
        check(repository.state.value.connected) { "Connect to the headset first" }
        check(repository.state.value.model.contains("AZ100")) {
            "These packages are only for the EAH-AZ100"
        }
        val left = battery(0)
        val right = battery(1)
        check(left >= 70 && right >= 70) {
            "Both earbuds must be at least 70% charged (L $left%, R $right%)"
        }
        val initial = queryState()
        check(initial.first == 257 || initial.first == 65535) {
            "Headset is not idle (${initial.first}/${initial.second})"
        }
        var partition = queryPartition()
        check(partition.storage == 0) { "Unsupported FOTA storage type" }
        check(partition.agentAddress in 0x4BE000..0x7FF000) {
            "Unexpected FOTA partition address"
        }
        check(file.length() <= partition.agentLength - PAGE_SIZE) {
            "Package does not fit in the FOTA partition"
        }
        val pages = buildPages(file.readBytes(), partition.agentAddress)
        val erasePages = ceil(file.length().toDouble() / ERASE_SIZE).toInt()

        repository.state.value = repository.state.value.copy(
            busy = true,
            fota = FotaState(running = true, phase = "Preparing"),
        )

        try {
            for (attempt in 1..3) {
                if (attempt > 1) {
                    onProgress("Reconnecting after role switch", 0f)
                    repository.reconnectForFota()
                    partition = queryPartition()
                    check(partition.storage == 0) { "Unsupported FOTA storage type" }
                }

                onProgress("Starting update", 0.01f)
                startTws()
                queryInterval()
                startTransaction()
                twsStartTransaction()
                writeState(ERASE_START)
                twsWriteState(ERASE_START)

                for (index in 0 until erasePages) {
                    val offset = index * ERASE_SIZE
                    if (attempt == 1 && offset + ERASE_SIZE <= partition.partnerLength) {
                        eraseTws(
                            partition.storage,
                            partition.agentAddress + offset,
                            ERASE_SIZE,
                            partition.partnerAddress + offset,
                            ERASE_SIZE,
                        )
                    } else {
                        eraseTws(
                            partition.storage,
                            partition.agentAddress + offset,
                            ERASE_SIZE,
                            0,
                            0,
                        )
                    }
                    onProgress("Erasing ${index + 1}/$erasePages", 0.02f + 0.18f * index / erasePages)
                }

                writeState(ERASE_COMPLETE)
                twsWriteState(ERASE_COMPLETE)
                writeState(WRITE_START)

                for (index in pages.indices step 2) {
                    val group = pages.subList(index, minOf(index + 2, pages.size))
                    program(partition.storage, group)
                    onProgress(
                        "Writing ${minOf(index + 2, pages.size)}/${pages.size}",
                        0.2f + 0.65f * minOf(index + 2, pages.size) / pages.size,
                    )
                }

                integrity(0, partition.storage)
                writeState(INTEGRITY_SUCCESS)
                val partnerOk = runCatching {
                    integrity(1, partition.storage)
                    true
                }.getOrElse { false }

                if (partnerOk) {
                    twsWriteState(INTEGRITY_SUCCESS)
                }

                val state = queryState()
                if (state.first == INTEGRITY_SUCCESS && state.second == INTEGRITY_SUCCESS) {
                    onProgress("Committing", 0.96f)
                    commit()
                    repository.state.value = repository.state.value.copy(
                        fota = FotaState(
                            completed = true,
                            phase = "Update committed",
                            progress = 1f,
                        ),
                        message = "Update committed; the headset is rebooting",
                    )
                    return
                }

                if (state.first == INTEGRITY_SUCCESS) {
                    onProgress("Switching to the other earbud", 0.9f)
                    runCatching {
                        repository.request(RACE_ROLE_SWITCH, timeoutMillis = 15000)
                    }
                    delay(2500)
                    continue
                }

                error("Unexpected FOTA state ${state.first}/${state.second}")
            }
            error("Update did not converge after three passes")
        } catch (t: Throwable) {
            repository.state.value = repository.state.value.copy(
                fota = FotaState(error = t.message ?: "Update failed"),
                error = t.message,
            )
            runCatching {
                repository.request(RACE_FOTA_STOP, byteArrayOf(7, 3, 1), 5000)
            }
        } finally {
            repository.state.value = repository.state.value.copy(busy = false)
        }
    }

    private suspend fun battery(role: Int): Int =
        repository.request(RACE_GET_BATTERY, byteArrayOf(role.toByte())).data
            .getOrNull(1)?.toInt()?.and(0xff) ?: 0

    private suspend fun queryState(): Pair<Int, Int> {
        val data = repository.request(RACE_TWS_QUERY_STATE).data
        check(data.size >= 4) { "Short TWS state response" }
        return data.u16(0) to data.u16(2)
    }

    private suspend fun queryPartition(): Partition {
        val data = repository.request(RACE_TWS_QUERY_PARTITION, byteArrayOf(0)).data
        check(data.size >= 19) { "Short partition response" }
        return Partition(
            storage = data[1].toInt() and 0xff,
            agentAddress = data.u32(2),
            agentLength = data.u32(6),
            partnerAddress = data.u32(11),
            partnerLength = data.u32(15),
        )
    }

    private suspend fun startTws() {
        repository.request(RACE_FOTA_START, byteArrayOf(3, 1), 15000)
    }

    private suspend fun queryInterval() {
        runCatching {
            repository.request(RACE_QUERY_INTERVAL, byteArrayOf(1, 0), 3000)
        }
    }

    private suspend fun startTransaction() {
        repository.request(RACE_START_TRANSACTION, timeoutMillis = 15000)
    }

    private suspend fun twsStartTransaction() {
        repository.request(RACE_TWS_START_TRANSACTION, timeoutMillis = 15000)
    }

    private suspend fun writeState(state: Int) {
        repository.request(RACE_WRITE_STATE, u16(state), 15000)
    }

    private suspend fun twsWriteState(state: Int) {
        repository.request(RACE_TWS_WRITE_STATE, u16(state) + u16(state), 15000)
    }

    private suspend fun eraseTws(
        storage: Int,
        agentAddress: Int,
        agentLength: Int,
        partnerAddress: Int,
        partnerLength: Int,
    ) {
        val payload = byteArrayOf(storage.toByte()) +
            u32(agentLength) + u32(agentAddress) +
            byteArrayOf(storage.toByte()) + u32(partnerLength) + u32(partnerAddress)
        repository.request(RACE_TWS_ERASE, payload, 15000)
    }

    private suspend fun program(storage: Int, pages: List<Pair<Int, ByteArray>>) {
        val payload = ByteArray(2 + pages.size * (5 + PAGE_SIZE))
        payload[0] = storage.toByte()
        payload[1] = pages.size.toByte()
        var offset = 2
        pages.forEach { (address, data) ->
            payload[offset++] = crc8(data).toByte()
            u32(address).copyInto(payload, offset)
            offset += 4
            data.copyInto(payload, offset)
            offset += PAGE_SIZE
        }
        repository.request(RACE_PAGE_PROGRAM, payload, 15000)
    }

    private suspend fun integrity(role: Int, storage: Int) {
        repository.request(
            RACE_INTEGRITY,
            byteArrayOf(1, role.toByte(), storage.toByte()),
            15000,
        )
    }

    private suspend fun commit() {
        repository.sendNoWait(RACE_TWS_COMMIT)
        for (index in 0 until 80) {
            if (!repository.state.value.connected) break
            delay(250)
        }
        runCatching { repository.reconnectForFota() }
    }

    private fun buildPages(data: ByteArray, startAddress: Int): List<Pair<Int, ByteArray>> {
        val pages = ArrayList<Pair<Int, ByteArray>>()
        var offset = 0
        while (offset < data.size) {
            val chunk = data.copyOfRange(offset, minOf(offset + PAGE_SIZE, data.size))
            val page = if (chunk.size == PAGE_SIZE) chunk else chunk + ByteArray(PAGE_SIZE - chunk.size) { 0xFF.toByte() }
            if (page.any { (it.toInt() and 0xff) != 0xff }) {
                pages.add((startAddress + offset) to page)
            }
            offset += PAGE_SIZE
        }
        return pages
    }

    private fun u16(value: Int): ByteArray =
        byteArrayOf((value and 0xff).toByte(), ((value ushr 8) and 0xff).toByte())

    private fun u32(value: Int): ByteArray = byteArrayOf(
        (value and 0xff).toByte(),
        ((value ushr 8) and 0xff).toByte(),
        ((value ushr 16) and 0xff).toByte(),
        ((value ushr 24) and 0xff).toByte(),
    )

    private fun ByteArray.u32(offset: Int): Int =
        (this[offset].toInt() and 0xff) or
            ((this[offset + 1].toInt() and 0xff) shl 8) or
            ((this[offset + 2].toInt() and 0xff) shl 16) or
            ((this[offset + 3].toInt() and 0xff) shl 24)

    private fun crc8(data: ByteArray): Int {
        var crc = 0
        data.forEach { byte ->
            crc = CRC8_TABLE[crc xor (byte.toInt() and 0xff)]
        }
        return BITREV4[crc ushr 4] or (BITREV4[crc and 0x0f] shl 4)
    }

    companion object {
        private const val ERASE_SIZE = 4096
        private const val PAGE_SIZE = 256

        private const val ERASE_START = 768
        private const val ERASE_COMPLETE = 769
        private const val WRITE_START = 784
        private const val INTEGRITY_SUCCESS = 785

        private const val RACE_GET_BATTERY = 3286
        private const val RACE_ROLE_SWITCH = 3287
        private const val RACE_TWS_QUERY_STATE = 7186
        private const val RACE_TWS_QUERY_PARTITION = 7188
        private const val RACE_FOTA_START = 7176
        private const val RACE_QUERY_INTERVAL = 7196
        private const val RACE_START_TRANSACTION = 7178
        private const val RACE_TWS_START_TRANSACTION = 7184
        private const val RACE_WRITE_STATE = 7174
        private const val RACE_TWS_WRITE_STATE = 7187
        private const val RACE_TWS_ERASE = 1074
        private const val RACE_PAGE_PROGRAM = 1026
        private const val RACE_INTEGRITY = 7169
        private const val RACE_TWS_COMMIT = 7185
        private const val RACE_FOTA_STOP = 7171

        private val BITREV4 = intArrayOf(0, 8, 4, 12, 2, 10, 6, 14, 1, 9, 5, 13, 3, 11, 7, 15)
        private val CRC8_TABLE = IntArray(256) { value ->
            var crc = value
            repeat(8) {
                crc = if (crc and 0x80 != 0) ((crc shl 1) xor 0x31) and 0xff else (crc shl 1) and 0xff
            }
            crc
        }
    }
}
