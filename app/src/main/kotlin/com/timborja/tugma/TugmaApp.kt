package com.timborja.tugma

import android.app.Application
import android.content.Context
import com.timborja.tugma.core.Brand
import com.timborja.tugma.core.CommandLog
import com.timborja.tugma.core.InMemoryCommandLog
import com.timborja.tugma.core.SpeakerSource
import com.timborja.tugma.cast.TlsCastConnector
import com.timborja.tugma.data.BluetoothRepository
import com.timborja.tugma.data.CastRepository
import com.timborja.tugma.data.DlnaRepository
import com.timborja.tugma.data.EventHub
import com.timborja.tugma.data.EveryBrandPause
import com.timborja.tugma.data.LinkplayRepository
import com.timborja.tugma.data.SceneStore
import com.timborja.tugma.data.StationsStore
import com.timborja.tugma.linkplay.LinkplayHttp
import com.timborja.tugma.data.NsdCastDiscoverer
import com.timborja.tugma.data.RedmiBudsRepository
import com.timborja.tugma.data.MulticastLockDiscoverer
import com.timborja.tugma.data.NetworkMonitor
import com.timborja.tugma.data.Settings
import com.timborja.tugma.data.SnapshotStore
import com.timborja.tugma.data.SonosRepository
import com.timborja.tugma.data.SoundcoreRepository
import com.timborja.tugma.eq.EqRepository
import com.timborja.tugma.eq.OutputMonitor
import com.timborja.tugma.sonos.SonosClient
import com.timborja.tugma.upnp.LanOnlyTransport
import com.timborja.tugma.upnp.LoggingTransport
import com.timborja.tugma.upnp.OkHttpTransport
import com.timborja.tugma.upnp.SsdpDiscoverer
import com.timborja.tugma.upnp.StreamLinkResolver
import com.timborja.tugma.upnp.dlna.UpnpServices

/** Manual DI: one container per process, created in [TugmaApp]. */
class AppContainer(context: Context) {
    val settings = Settings(context)
    val log: CommandLog = InMemoryCommandLog()
    val network = NetworkMonitor(context)
    val snapshots = SnapshotStore(context)
    private val lanTransport = LoggingTransport(LanOnlyTransport(OkHttpTransport(OkHttpTransport.lanClient())), log)
    /** Live UPnP event subscriptions (Sonos speaker screen). */
    val events = EventHub(context, lanTransport)
    val sonos = SonosRepository(
        settings = settings,
        log = log,
        realTransport = lanTransport,
        realDiscoverer = MulticastLockDiscoverer(context, SsdpDiscoverer(SonosClient.ZONE_PLAYER_ST)),
        snapshots = snapshots,
    )
    val dlna = DlnaRepository(
        settings = settings,
        log = log,
        realTransport = lanTransport,
        realDiscoverer = MulticastLockDiscoverer(context, SsdpDiscoverer(UpnpServices.MEDIA_RENDERER_ST)),
    )

    val cast = CastRepository(
        settings = settings,
        log = log,
        realConnector = TlsCastConnector(),
        realDiscoverer = NsdCastDiscoverer(context),
    )

    val linkplay = LinkplayRepository(
        settings = settings,
        log = log,
        // Accepts WiiM's self-signed HTTPS; LanOnlyTransport keeps it to private-network hosts.
        realTransport = LoggingTransport(LanOnlyTransport(OkHttpTransport(LinkplayHttp.lanClient())), log),
        realDiscoverer = MulticastLockDiscoverer(context, SsdpDiscoverer(UpnpServices.MEDIA_RENDERER_ST)),
    )

    val bluetooth = BluetoothRepository(context)
    val eq = EqRepository(context)
    val stations = StationsStore(context)
    /** Reads radio playlist files (.pls, .m3u…) on the internet, so not through the LAN-only guard. */
    val streamLinks = StreamLinkResolver(LoggingTransport(OkHttpTransport(), log))
    val scenes = SceneStore(context)
    val output = OutputMonitor(context)
    val soundcore = SoundcoreRepository(context, log)
    val redmi = RedmiBudsRepository(context, log)

    /** Every brand's speakers. New adapters get added here. */
    val sources: List<SpeakerSource> = listOf(sonos, linkplay, dlna, cast)

    fun source(brand: Brand): SpeakerSource? = sources.firstOrNull { it.brand == brand }

    /** Pause all / Resume on the Speakers tab, every brand. */
    val pause = EveryBrandPause(sonos, sources.filter { it.brand != Brand.SONOS })

    /** Demo mode swaps every source between real and fake speakers. */
    fun setDemoMode(on: Boolean) {
        settings.setDemoMode(on)
        sonos.clear()
        dlna.clear()
        cast.clear()
        linkplay.clear()
    }

    fun resetDemo() {
        sonos.resetDemo()
        dlna.resetDemo()
        cast.resetDemo()
        linkplay.resetDemo()
    }
}

class TugmaApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
