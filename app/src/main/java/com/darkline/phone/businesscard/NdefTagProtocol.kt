// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.businesscard

/** Private DarkLine AID carrying a Type 4-style NDEF file, read-only. APDUs never accept writes. */
internal class NdefTagProtocol(private val message: ByteArray) {
    companion object {
        val SELECT_AID get() = byteArrayOf(0, 0xA4.toByte(), 4, 0, 8, 0xF0.toByte(), 0x44, 0x4C, 0x43, 0x41, 0x52, 0x44, 0x31, 0)
        val SELECT_CC get() = byteArrayOf(0, 0xA4.toByte(), 0, 0x0C, 2, 0xE1.toByte(), 3)
        val SELECT_NDEF get() = byteArrayOf(0, 0xA4.toByte(), 0, 0x0C, 2, 0xE1.toByte(), 4)
        val OK get() = byteArrayOf(0x90.toByte(), 0)
        val DENIED get() = byteArrayOf(0x69, 0x85.toByte())
        const val MAX_NDEF_BYTES = 2200
        const val READ_MAX = 240
        fun readCommand(offset: Int, count: Int) = byteArrayOf(
            0, 0xB0.toByte(), (offset shr 8).toByte(), offset.toByte(), count.toByte()
        )
    }

    init { require(message.isNotEmpty() && message.size <= MAX_NDEF_BYTES) }
    private val file = byteArrayOf((message.size shr 8).toByte(), message.size.toByte()) + message
    private val cc = byteArrayOf(
        0, 15, 0x20, 0, READ_MAX.toByte(), 0, READ_MAX.toByte(),
        4, 6, 0xE1.toByte(), 4, 0x10, 0, 0, 0xFF.toByte()
    )
    private var selectedApplication = false
    private var selectedFile: ByteArray? = null
    private var cleared = false

    @Synchronized fun clear() {
        file.fill(0)
        selectedApplication = false
        selectedFile = null
        cleared = true
    }

    @Synchronized fun response(command: ByteArray): ByteArray {
        if (cleared) return DENIED
        if (command.contentEquals(SELECT_AID) || command.contentEquals(SELECT_AID.copyOf(SELECT_AID.size - 1))) {
            selectedApplication = true
            selectedFile = null
            return OK
        }
        if (!selectedApplication) return DENIED
        if (command.contentEquals(SELECT_CC) || command.contentEquals(SELECT_CC + byteArrayOf(0))) {
            selectedFile = cc
            return OK
        }
        if (command.contentEquals(SELECT_NDEF) || command.contentEquals(SELECT_NDEF + byteArrayOf(0))) {
            selectedFile = file
            return OK
        }
        if (command.size != 5 || command[0] != 0.toByte() || command[1] != 0xB0.toByte()) {
            return byteArrayOf(0x6D, 0)
        }
        val bytes = selectedFile ?: return DENIED
        val offset = ((command[2].toInt() and 255) shl 8) or (command[3].toInt() and 255)
        val count = command[4].toInt() and 255
        if (count !in 1..READ_MAX || offset > bytes.size || count > bytes.size - offset) return byteArrayOf(0x6B, 0)
        return bytes.copyOfRange(offset, offset + count) + OK
    }
}
