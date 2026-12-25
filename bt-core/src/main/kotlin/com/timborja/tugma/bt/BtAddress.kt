package com.timborja.tugma.bt

/** Bluetooth addresses identify a person's device for good, so logs that can be shared only get the end of them. */
object BtAddress {
    private val MAC = Regex("(?:[0-9A-Fa-f]{2}:){4}([0-9A-Fa-f]{2}:[0-9A-Fa-f]{2})")

    /** Replaces every address in [text], leaving the last two bytes to tell devices apart: `XX:XX:XX:XX:3A:7F`. */
    fun masked(text: String): String = MAC.replace(text) { "XX:XX:XX:XX:" + it.groupValues[1] }
}
