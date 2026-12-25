package com.timborja.tugma.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Everything in the stream, or an [IOException] once it passes [limit] bytes. For files the user picks, which can be anything. */
fun InputStream.readAtMost(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (true) {
        val n = read(buf)
        if (n < 0) return out.toByteArray()
        if (out.size() + n.toLong() > limit) throw IOException("That file is too large")
        out.write(buf, 0, n)
    }
}

object ShareText {
    /** Android crashes the app that shares much more than this (about 1 MB for everything in flight). */
    const val MAX_CHARS = 100_000

    /** Keeps the end of a long log, which is the newest part, and says that the start is missing. */
    fun fit(text: String, max: Int = MAX_CHARS): String =
        if (text.length <= max) text else "(Earlier lines left out; the log is too long to share whole.)\n" + text.takeLast(max)
}
