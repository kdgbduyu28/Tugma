package com.timborja.tugma.core

import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LimitsTest {
    @Test
    fun `files up to the limit are read whole, larger ones refused`() {
        val bytes = ByteArray(20_000) { it.toByte() }
        assertContentEquals(bytes, bytes.inputStream().readAtMost(20_000))
        assertFailsWith<IOException> { bytes.inputStream().readAtMost(19_999) }
        assertEquals(0, ByteArray(0).inputStream().readAtMost(10).size)
    }

    @Test
    fun `long shares keep their newest part`() {
        assertEquals("short", ShareText.fit("short"))
        val cut = ShareText.fit("old".repeat(10) + "newest", max = 6)
        assertTrue(cut.endsWith("\nnewest"))
        assertTrue("left out" in cut)
    }
}
