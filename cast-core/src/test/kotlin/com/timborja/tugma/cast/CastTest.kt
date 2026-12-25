package com.timborja.tugma.cast

import com.timborja.tugma.cast.demo.FakeCastHousehold
import com.timborja.tugma.core.InMemoryCommandLog
import com.timborja.tugma.core.TransportState
import com.timborja.tugma.upnp.NotLocalNetworkException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CastFramesTest {
    @Test
    fun `encodes the CastMessage protobuf exactly`() {
        val m = CastMessage("sender-0", "receiver-0", "a", "{}")
        val expected = byteArrayOf(0x08, 0x00, 0x12, 0x08) + "sender-0".toByteArray() +
            byteArrayOf(0x1A, 0x0A) + "receiver-0".toByteArray() +
            byteArrayOf(0x22, 0x01) + "a".toByteArray() +
            byteArrayOf(0x28, 0x00, 0x32, 0x02) + "{}".toByteArray()
        assertContentEquals(expected, CastFrames.encode(m))
        val framed = CastFrames.frame(m)
        assertContentEquals(byteArrayOf(0, 0, 0, expected.size.toByte()), framed.copyOfRange(0, 4))
    }

    @Test
    fun `round trips long payloads with multi-byte varints and utf8`() {
        val payload = """{"type":"SET_VOLUME","note":"${"ñ".repeat(300)}"}"""
        val m = CastMessage("sender-0", "web-12", CastNamespaces.RECEIVER, payload)
        val back = CastFrames.decode(CastFrames.encode(m))
        assertEquals(m, back)
        assertEquals("SET_VOLUME", back.type)
    }

    @Test
    fun `skips unknown fields and rejects truncation`() {
        val withExtra = CastFrames.encode(CastMessage("s", "d", "n", "{}")) + byteArrayOf(0x40, 0x05) // field 8 varint
        assertEquals("n", CastFrames.decode(withExtra).namespace)
        assertFailsWith<java.io.IOException> { CastFrames.decode(byteArrayOf(0x12, 0x10, 0x41)) }
    }

    @Test
    fun `lengths that overflow or run past the end are errors`() {
        // Field 2 with length Int.MAX_VALUE: position + length wraps around to a negative number.
        val huge = byteArrayOf(0x12, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x07, 0x41)
        assertFailsWith<java.io.IOException> { CastFrames.decode(huge) }
        assertFailsWith<java.io.IOException> { CastFrames.decode(byteArrayOf(0x41, 0x01)) } // fixed64 with one byte
        assertFailsWith<java.io.IOException> { CastFrames.decode(byteArrayOf(0x45, 0x01)) } // fixed32 with one byte
    }
}

class CastJsonTest {
    @Test
    fun `parses receiver and media status`() {
        val receiver = Json.parseToJsonElement(
            """{"requestId":1,"status":{"applications":[{"appId":"CC1AD845","displayName":"Default Media Receiver",
            "isIdleScreen":false,"namespaces":[{"name":"urn:x-cast:com.google.cast.media"}],"sessionId":"abc",
            "statusText":"Casting","transportId":"web-7"}],"volume":{"controlType":"attenuation","level":0.35,
            "muted":false,"stepInterval":0.05}},"type":"RECEIVER_STATUS"}""",
        ).jsonObject
        val r = CastJson.receiverStatus(receiver)
        assertEquals(0.35, r.volumeLevel)
        assertEquals(false, r.muted)
        assertEquals("web-7", r.mediaApp?.transportId)

        val media = Json.parseToJsonElement(
            """{"type":"MEDIA_STATUS","requestId":2,"status":[{"mediaSessionId":3,"playerState":"BUFFERING",
            "media":{"metadata":{"metadataType":3,"title":"Kathang Isip","artist":"Ben&Ben"}}}]}""",
        ).jsonObject
        val ms = CastJson.mediaStatus(media)!!
        assertEquals(3, ms.mediaSessionId)
        assertEquals("Kathang Isip", ms.title)
        assertEquals("Ben&Ben", ms.artist)
        assertEquals(TransportState.TRANSITIONING, CastJson.transport(ms.playerState))
        assertNull(CastJson.mediaStatus(Json.parseToJsonElement("""{"type":"MEDIA_STATUS","status":[]}""").jsonObject))
    }

    @Test
    fun `nulls and wrong types where objects belong don't break status`() {
        fun json(s: String) = Json.parseToJsonElement(s).jsonObject
        val loading = CastJson.mediaStatus(json("""{"status":[{"mediaSessionId":3,"playerState":"BUFFERING","media":{"metadata":null,"duration":null}}]}"""))!!
        assertEquals(3, loading.mediaSessionId)
        assertNull(loading.title)
        assertNull(loading.durationSeconds)
        assertNull(CastJson.mediaStatus(json("""{"status":[null]}""")))
        assertEquals(3, CastJson.mediaStatus(json("""{"status":[{"mediaSessionId":3,"media":null}]}"""))?.mediaSessionId)

        val odd = CastJson.receiverStatus(json("""{"status":{"volume":null,"applications":[null,{"appId":"X","namespaces":[null,"a"]}]}}"""))
        assertNull(odd.volumeLevel)
        assertEquals(listOf("X"), odd.apps.map { it.appId })
        assertNull(CastMessage("s", "d", "n", """{"type":{},"requestId":[1]}""").type)
    }

    @Test
    fun `txt records and groups`() {
        val d = CastDevice.fromTxt(
            mapOf("id" to "abc123".toByteArray(), "fn" to "Kusina".toByteArray(), "md" to "Google Cast Group".toByteArray(), "rs" to null),
            "Google-Cast-Group-abc123", "192.168.1.60", 32012,
        )
        assertEquals("abc123", d.id)
        assertEquals("Kusina", d.name)
        assertTrue(d.isGroup)
        assertEquals("Speaker group from Google Home (read-only)", d.toSummary().roleLabel)
        val bare = CastDevice.fromTxt(emptyMap(), "Living-Room-123", "192.168.1.61", 8009)
        assertEquals("Living-Room", bare.name)
        assertEquals("Living-Room-123", bare.id)
    }
}

class CastPlaybackTest {
    private val fake = FakeCastHousehold()
    private val log = InMemoryCommandLog()
    private val client = CastClient(fake, log, timeoutMillis = 2_000)
    private fun playback(name: String): CastPlayback {
        val d = fake.devices.first { it.info.name == name }.info
        return CastPlayback(client, d.host, d.port)
    }

    @Test
    fun `status answers heartbeat and reads volume and media`() = runTest {
        val s = playback("Kwarto Speaker").status()
        assertEquals(25, s.volume)
        assertEquals(false, s.muted)
        assertEquals(TransportState.PLAYING, s.transport)
        assertEquals("Demo Radio", s.title)
        assertEquals("Tugma FM", s.artist)
        assertTrue("PONG" in fake.received, "heartbeat PING must be answered")
        assertTrue(log.entries.value.any { it.method == "CAST" && it.requestBody.contains("GET_STATUS") })
    }

    @Test
    fun `volume and mute`() = runTest {
        val p = playback("Kwarto Speaker")
        p.setVolume(60)
        p.setMuted(true)
        val s = p.status()
        assertEquals(60, s.volume)
        assertEquals(true, s.muted)
    }

    @Test
    fun `pause play and stop through the media namespace`() = runTest {
        val p = playback("Buong Bahay")
        assertEquals(TransportState.PAUSED, p.status().transport)
        p.play()
        assertEquals(TransportState.PLAYING, p.status().transport)
        p.next()
        assertTrue(p.status().title!!.contains("skipped 1"))
        p.stop()
        assertEquals(TransportState.UNKNOWN, p.status().transport, "app still running but nothing loaded")
    }

    @Test
    fun `apps without the media namespace refuse playback but allow volume`() = runTest {
        val p = playback("Sala TV")
        val s = p.status()
        assertEquals("Casting: Demo Music App", s.title)
        val e = assertFailsWith<CastException> { p.pause() }
        assertTrue("doesn't accept playback control" in e.message!!)
        p.setVolume(10)
        assertEquals(10, p.status().volume)
    }

    @Test
    fun `idle device reports nothing casting`() = runTest {
        val p = playback("Opisina Display")
        assertEquals(TransportState.NO_MEDIA, p.status().transport)
        assertEquals("Nothing is casting to this device", assertFailsWith<CastException> { p.play() }.message)
    }

    @Test
    fun `tls connector refuses public hosts`() = runTest {
        assertFailsWith<NotLocalNetworkException> { TlsCastConnector().connect("8.8.8.8", 8009) }
    }
}

class CastTimeoutTest {
    @Test
    fun `a silent device is reported as not answering`() = runTest {
        var closed = false
        val silent = object : CastConnection {
            override suspend fun send(message: CastMessage) = Unit
            override suspend fun receive(): CastMessage = awaitCancellation()
            override fun close() { closed = true }
        }
        val e = assertFailsWith<CastException> { CastPlayback(CastClient({ _, _ -> silent }, timeoutMillis = 2_000), "192.168.50.9", 8009).status() }
        assertTrue("didn't answer" in e.message!!)
        assertTrue(closed)
    }
}

class CastPlayUrlTest {
    private val fake = FakeCastHousehold()
    private val client = CastClient(fake, null, timeoutMillis = 2_000)
    private fun playback(name: String): CastPlayback {
        val d = fake.devices.first { it.info.name == name }.info
        return CastPlayback(client, d.host, d.port)
    }

    @Test
    fun `playUrl launches the default media receiver when needed, then loads`() = runTest {
        val display = playback("Opisina Display")
        display.playUrl("https://radio.example/live.aac", "Example FM")
        assertTrue("LAUNCH" in fake.received)
        assertTrue("LOAD" in fake.received)
        assertEquals("https://radio.example/live.aac", fake.lastLoaded)
        val s = display.status()
        assertEquals(TransportState.PLAYING, s.transport)
        assertEquals("Example FM", s.title)
    }

    @Test
    fun `playUrl reuses a running default media receiver`() = runTest {
        fake.received.clear()
        playback("Kwarto Speaker").playUrl("http://radio.example/a.mp3", "A", live = false)
        assertTrue("LAUNCH" !in fake.received)
        assertEquals("http://radio.example/a.mp3", fake.lastLoaded)
    }

    @Test
    fun `playUrl waits for a receiver that's slow to start`() = runTest {
        fake.launchPolls = 3
        playback("Opisina Display").playUrl("https://radio.example/hls/live.m3u8?token=1", "HLS FM")
        assertEquals("https://radio.example/hls/live.m3u8?token=1", fake.lastLoaded)
        val media = fake.lastLoadedMedia!!
        assertEquals("application/x-mpegURL", media["contentType"]?.jsonPrimitive?.content)
        assertEquals("LIVE", media["streamType"]?.jsonPrimitive?.content)
    }

    @Test
    fun `a failed load explains itself`() = runTest {
        val e = assertFailsWith<CastException> { playback("Kwarto Speaker").playUrl("http://radio.example/station.pls", "Playlist") }
        assertTrue("couldn't play that link" in e.message!!)
    }
}

class CastMediaTest {
    @Test
    fun `content types by extension`() {
        assertEquals("audio/mpeg", CastMedia.contentType("http://x/stream"))
        assertEquals("audio/aac", CastMedia.contentType("http://x/live.AAC?sid=2"))
        assertEquals("audio/ogg", CastMedia.contentType("http://x/a.opus"))
        assertEquals("application/dash+xml", CastMedia.contentType("http://x/manifest.mpd#t=1"))
        assertEquals("audio/mpeg", CastMedia.contentType("http://x.example/"), "a host's dot isn't an extension")
    }

    @Test
    fun `load errors become readable`() {
        assertTrue("couldn't play" in CastMedia.loadError("Cast device answered LOAD_FAILED: INVALID_COMMAND"))
        assertTrue("Something else" in CastMedia.loadError("Cast device answered LOAD_CANCELLED"))
        assertEquals("Socket closed", CastMedia.loadError("Socket closed"))
    }
}

class CastProbeTest {
    @Test
    fun `probe finds a Cast device by address and ignores other hosts`() = runTest {
        val fake = FakeCastHousehold()
        val client = CastClient(fake, null, timeoutMillis = 2_000)
        val d = client.probe("192.168.50.41")
        assertEquals("ip:192.168.50.41:8009", d?.id)
        assertEquals(CastDevice.BY_IP_MODEL, d?.model)
        assertEquals(null, client.probe("192.168.50.99"))
    }
}

class CastStopTest {
    @Test
    fun `stopCasting closes the app with its session id`() = runTest {
        val fake = FakeCastHousehold()
        val client = CastClient(fake, null, timeoutMillis = 2_000)
        val d = fake.devices.first { it.info.name == "Kwarto Speaker" }.info
        val p = CastPlayback(client, d.host, d.port)
        p.stopCasting()
        assertEquals(TransportState.NO_MEDIA, p.status().transport)
        assertTrue(runCatching { p.stopCasting() }.isFailure)
    }
}

class CastSeekTest {
    @Test
    fun `seek moves within a loaded track, live streams have no length`() = runTest {
        val fake = FakeCastHousehold()
        val client = CastClient(fake, null, timeoutMillis = 2_000)
        val d = fake.devices.first { it.info.name == "Kwarto Speaker" }.info
        val p = CastPlayback(client, d.host, d.port)

        assertEquals(com.timborja.tugma.core.MediaPosition(12, 180), p.position())
        p.seek(90)
        assertEquals(90, p.position()?.elapsedSeconds)
        assertTrue("SEEK" in fake.received)

        p.playUrl("https://radio.example/live.aac", "Live", live = true)
        assertTrue(p.position()?.seekable == false)
        assertFailsWith<CastException> { p.seek(10) }

        val idle = fake.devices.first { it.info.name == "Opisina Display" }.info
        assertNull(CastPlayback(client, idle.host, idle.port).position())
    }
}
