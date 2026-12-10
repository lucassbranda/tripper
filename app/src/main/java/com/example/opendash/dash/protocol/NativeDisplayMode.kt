package com.example.opendash.dash.protocol

/**
 * Inbound display-mode event verified by static inspection of the supplied
 * official Android app: 09/07, one byte, 55 = analog, AA = digital.
 * Unknown values must never change projection state.
 */
enum class NativeDisplayMode {
    UNKNOWN, ANALOG, DIGITAL;
    companion object {
        fun fromEvent(type: Int, sub: Int, value: ByteArray): NativeDisplayMode? {
            if (type != 0x09 || sub != 0x07 || value.size != 1) return null
            return when (value[0].toInt() and 0xff) {
                0x55 -> ANALOG
                0xaa -> DIGITAL
                else -> null
            }
        }
    }
}
