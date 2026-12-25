package com.timborja.tugma.bt

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class BtAddressTest {
    @Test
    fun `only the last two bytes of an address stay readable`() {
        assertEquals("XX:XX:XX:XX:3A:7F", BtAddress.masked("AC:12:2F:10:3A:7F"))
        assertEquals("connected to XX:XX:XX:XX:3a:7f, channel 5", BtAddress.masked("connected to ac:12:2f:10:3a:7f, channel 5"))
        assertEquals("DEMO:REDMI", BtAddress.masked("DEMO:REDMI"))
    }
}
