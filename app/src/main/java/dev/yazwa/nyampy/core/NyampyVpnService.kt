package dev.yazwa.nyampy.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.RemoteException
import android.os.StrictMode
import android.os.SystemClock
import android.util.Log
import dev.yazwa.nyampy.MainActivity
import dev.yazwa.nyampy.R
import dev.yazwa.nyampy.data.ConnectionStore
import java.net.Inet4Address
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The VPN itself: one service that is both the VpnService (it owns the TUN descriptor) and
 * the AIDL facade the UI talks to, modelled on v2rayNG's CoreVpnService. It runs in ":core"
 * next to [MihomoCore], comes up as a foreground service on connect, and answers three start
 * paths with the same code: the app's connect command, the QS tile, and the system's own
 * Always-on restart (a null intent / the VpnService interface action) — the last only when
 * auto-reconnect says so: off, the restart is declined, the tunnel stays down and the fall
 * notice's Reconnect is the way back. Auto-reconnect owns a fall's aftermath too: answered
 * at once, the climb back beginning the moment the fall is finished — no waiting — and the
 * fall notice edited to the outcome: restored, or the failure that ended it. Three falls
 * in a row that a foreign VPN caused stand the auto-reconnect down: a fight the VPN keeps
 * winning is a loop, not a connection.
 *
 * An explicit connect replaces the VPN interface and restarts the core with the selected
 * profile so applications receive a network change and reconnect their existing sockets.
 *
 * The same reload, silent and invisible, answers the network handovering under the tunnel
 * (v2rayNG's NetworkMonitor, its shape kept): the core's outbound sockets ride the physical
 * network the system's own request names, and a switch — cellular to Wi-Fi, a Wi-Fi's own
 * reconnect — strands them on the network that went away, where a cheap ROM's radios leave
 * them half-open: writes sink in, nothing comes back, the state machine still calling the
 * tunnel up. A handover re-dials the core onto whatever now carries the traffic, silently,
 * the toggle never asked: the phone kept the tunnel alive through the switch, so the
 * re-dial is maintenance, not a bring-back — auto-reconnect is for the phones that
 * strangle tunnels, and on the ones that don't, the tunnel simply rides on. A fall the
 * re-dial cannot mend — and the revoke another VPN's arrival brings — stops the tunnel
 * and says so out loud: an alert notification with a Reconnect button of its own. The revoke is also asked for directly, every few seconds while the tunnel
 * runs: prepare() answers null exactly while this app is the system's VPN of record, so
 * a ROM that never delivers onRevoke — a dead tunnel the state machine still calls
 * up — falls the same way, seconds late at worst. And a ROM that goes further, granting
 * the other VPN without revoking this one and keeping prepare() null, is caught by the
 * same poll's other question: a VPN routing this app is never this app's own — the app
 * is excluded from its own tunnel — so a VPN transport on the active network falls the
 * tunnel too. That fall is soft on the interface: the fd stays, because this ROM removes
 * the foreign VPN together with ours the moment our own interface dies — the interface
 * retires at the next connect instead, never on the fall.
 */
class NyampyVpnService : VpnService() {
    companion object {
        private const val TAG = "Nyampy/VpnService"
        private const val CHANNEL_ID = "nyampy-core"
        private const val NOTIFICATION_ID = 1

        /** The interrupted-tunnel alert's own channel and slot — never the running one's. */
        private const val ALERT_CHANNEL_ID = "nyampy-alerts"
        private const val ALERT_NOTIFICATION_ID = 2

        /**
         * The TUN interface a soft fall left standing. A foreign VPN holding the system
         * cannot be torn down together with ours — this ROM removes the newcomer when the
         * authorized VPN's own interface dies — so the fd outlives the service instead,
         * retiring at the next connect or with the process. Companion-level on purpose:
         * the service may die long before either happens.
         */
        @Volatile
        private var keptTun: ParcelFileDescriptor? = null

        /**
         * How long a handover waits before its re-dial: switches flap — a Wi-Fi reconnect
         * bounces the underlying network around — and every flap restarts the wait, so a
         * storm folds into one re-dial (v2rayNG's own debounce).
         */
        private const val HANDOVER_DEBOUNCE_MILLIS = 1_000L

        /**
         * How often the authorization is re-asked while the tunnel runs. prepare() answers
         * null exactly while this app is the system's VPN of record, so a ROM that never
         * delivers onRevoke leaves a dead VPN claiming to be up for at most this long —
         * and no longer. The question costs a binder round trip, and nothing a user can
         * see changes in the seconds between two answers: a quarter of a minute is the
         * interactive cadence, a full one while the screen is off.
         */
        private const val AUTHORIZATION_CHECK_MILLIS = 15_000L

        /** [AUTHORIZATION_CHECK_MILLIS] with nobody looking: the same answer, one a minute. */
        private const val AUTHORIZATION_CHECK_IDLE_MILLIS = 60_000L

        /**
         * How often the running notification's speed is refreshed. Two seconds keeps
         * the number alive without turning the shade into a metronome; the system
         * throttles anything much faster anyway. Only while the screen is on and the
         * notification is allowed to be seen: with nobody looking the counters are
         * re-baselined on the way back instead of read every other second.
         */
        private const val SPEED_SAMPLE_MILLIS = 2_000L

        /**
         * How many times in a row auto-reconnect may answer a foreign-VPN fall before it
         * stands down: each answer is a fight for the slot, and a fight the VPN keeps
         * winning is a loop otherwise. Reset the moment a tunnel stays up.
         */
        private const val AUTO_RECONNECT_ATTEMPT_CAP = 3

        /**
         * How long a fresh tunnel gets to answer its first request before the session is
         * announced anyway. A healthy profile answers in a hundred milliseconds; a
         * WireGuard endpoint spends a round trip on its handshake, and the first request
         * of a session lands exactly there.
         */
        private const val WARM_UP_BUDGET_MILLIS = 6_000L

        /**
         * The longest one warm-up probe may hold the worker. The budget above is the
         * session's, not one request's: sliced this way the wait stays cancellable — a
         * tap that calls the bring-up off lands on the next slice, not after six seconds.
         */
        private const val WARM_UP_SLICE_MILLIS = 2_000L

        const val ACTION_CONNECT = "dev.yazwa.nyampy.core.CONNECT"
        const val ACTION_DISCONNECT = "dev.yazwa.nyampy.core.DISCONNECT"

        /** The TUN's own address; the core receives everything routed into it. */
        private const val TUN_ADDRESS = "172.19.0.1"
        private const val TUN_PREFIX = 30
        private const val TUN_MTU = 1500

        /**
         * The tunnel's LAN-friendly shape, the "bypass LAN" preset's own blocks: they
         * add up to the public internet only. One 0.0.0.0/0 route would swallow the
         * local network as well, and while the core's routing rules send private
         * ranges direct, the detour still costs LAN apps their broadcast and multicast
         * shouts: a discovery packet that enters the tunnel lands on the core's own
         * sockets, which cannot broadcast on the LAN's behalf — exactly how KDE
         * Connect breaks under a full tunnel. The blocks leave out the private ranges
         * (10/8, 172.16/12, 192.168/16) and the 224–255 tail (multicast, the reserved
         * class E, and the 255.255.255.255 broadcast) — v2rayNG's "bypass LAN" preset
         * without its 240/4 entry, so the global broadcast stays local too. Loopback
         * never reaches the route table — the kernel's local table wins first — and
         * the core's own traffic is excluded from the VPN anyway, so the only traffic
         * whose path changes is the LAN's: it rides the physical network as if the
         * VPN were off.
         */
        internal val ROUTED_IP_BLOCKS = listOf(
            "0.0.0.0" to 5,
            "8.0.0.0" to 7,
            "11.0.0.0" to 8,
            "12.0.0.0" to 6,
            "16.0.0.0" to 4,
            "32.0.0.0" to 3,
            "64.0.0.0" to 2,
            "128.0.0.0" to 3,
            "160.0.0.0" to 5,
            "168.0.0.0" to 6,
            "172.0.0.0" to 12,
            "172.32.0.0" to 11,
            "172.64.0.0" to 10,
            "172.128.0.0" to 9,
            "173.0.0.0" to 8,
            "174.0.0.0" to 7,
            "176.0.0.0" to 4,
            "192.0.0.0" to 9,
            "192.128.0.0" to 11,
            "192.160.0.0" to 13,
            "192.169.0.0" to 16,
            "192.170.0.0" to 15,
            "192.172.0.0" to 14,
            "192.176.0.0" to 12,
            "192.192.0.0" to 10,
            "193.0.0.0" to 8,
            "194.0.0.0" to 7,
            "196.0.0.0" to 6,
            "200.0.0.0" to 5,
            "208.0.0.0" to 4,
        )

        fun startConnect(context: Context) {
            context.startForegroundService(
                Intent(context, NyampyVpnService::class.java).setAction(ACTION_CONNECT),
            )
        }

        fun startDisconnect(context: Context) {
            val intent = Intent(context, NyampyVpnService::class.java).setAction(ACTION_DISCONNECT)
            // The service is foreground while running, so a plain start is enough there; a
            // not-yet-started service answers DISCONNECT by stopping immediately.
            try {
                context.startService(intent)
            } catch (_: Exception) {
                context.startForegroundService(intent)
            }
        }
    }

    private val delayWorker = ThreadPoolExecutor(
        TunnelClient.MAX_PARALLEL_DELAY_TESTS,
        TunnelClient.MAX_PARALLEL_DELAY_TESTS,
        20L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(TunnelClient.MAX_PARALLEL_DELAY_TESTS),
    ) { Thread(it, "vpn-delay") }.apply { allowCoreThreadTimeOut(true) }

    private val binder = object : ITunnelService.Stub() {
        override fun connect() {
            // Same path as the intent route: through onStartCommand, in one place.
            startService(Intent(this@NyampyVpnService, NyampyVpnService::class.java).setAction(ACTION_CONNECT))
        }

        override fun disconnect() {
            startService(Intent(this@NyampyVpnService, NyampyVpnService::class.java).setAction(ACTION_DISCONNECT))
        }

        override fun connectedAtMillis(): Long = MihomoCore.upSince()

        override fun trafficBytes(): LongArray = MihomoCore.trafficBytes()

        override fun measureDelay(configJson: String?, testUrl: String?, timeoutMillis: Long, result: IDelayResult?) {
            if (result == null) return
            try {
                delayWorker.execute {
                    val delay = MihomoCore.measureOutboundDelay(
                        configJson.orEmpty(),
                        testUrl.orEmpty(),
                        timeoutMillis,
                    )
                    reportDelay(result, delay)
                }
            } catch (_: RejectedExecutionException) {
                reportDelay(result, -1L)
            }
        }

        override fun measureLiveDelay(testUrl: String?): Long =
            MihomoCore.measureLiveDelay(testUrl.orEmpty())

        override fun coreVersion(): String = MihomoCore.coreVersion()

        override fun coreLogs(): String = MihomoCore.coreLogs()

        override fun registerCallback(callback: ITunnelCallback?) {
            if (callback != null) MihomoCore.register(callback)
        }

        override fun unregisterCallback(callback: ITunnelCallback?) {
            if (callback != null) MihomoCore.unregister(callback)
        }
    }

    private fun reportDelay(result: IDelayResult, delay: Long) {
        try {
            result.onResult(delay)
        } catch (_: RemoteException) {
            // The requesting process has disconnected.
        }
    }

    // Read from the connectivity callbacks' thread as well as the worker — the watch's
    // underlying-networks declaration asks whether the interface stands.
    @Volatile
    private var tunInterface: ParcelFileDescriptor? = null

    /**
     * The settings the live interface was built for. A config swap that leaves this shape
     * alone reloads the core in place: the TUN stays up, no re-authorization, no flicker.
     */
    @Volatile
    private var tunShape: Triple<Boolean, Set<String>, Boolean>? = null


    /** All VPN setup/teardown runs here; concurrent commands are collapsed by the lock. */
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "vpn-worker") }
    private val commandGeneration = AtomicInteger(0)

    @Volatile
    private var destroyed = false

    @Volatile
    private var latestStartId = 0

    /**
     * The physical network the tunnel last rode, as the system's own request names it —
     * null from [onLost] until the next [onAvailable]. [Volatile][Volatile] because the
     * connectivity callbacks arrive off this service's threads.
     */
    @Volatile
    private var upstream: Network? = null

    /** Whether the watch's first report already named the network we are on. */
    @Volatile
    private var watchSeeded = false

    @Volatile
    private var watching = false

    /** The watch's own handle on the connectivity service, for the default's transports. */
    @Volatile
    private var connectivityManager: ConnectivityManager? = null

    /**
     * Bumped every time the watch stops: a re-dial from an older watch drops instead of
     * bringing a stopped tunnel back — nothing resurrects the VPN after a revoke.
     */
    private val watchGeneration = AtomicInteger(0)

    /** The handover timer's own looper; holds re-dials and authorization checks only. */
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Whether the screen is on. The running notification's rate line is the only reader
     * the speed sampler has, and a screen that is off has none: the tick keeps the core
     * process awake for a number nobody is looking at. Seeded from the power manager at
     * service creation, then followed off the system's own broadcasts.
     */
    @Volatile
    private var screenOn = true

    private var screenReceiver: BroadcastReceiver? = null

    private val trafficSample: Runnable = Runnable {
        if (destroyed || !MihomoCore.isRunning) return@Runnable
        worker.execute {
            if (MihomoCore.isRunning) {
                MihomoCore.sampleTraffic()
                mainHandler.postDelayed(trafficSample, 5_000L)
            }
        }
    }

    // ----------------------------------------------------- the notification's speed
    /** The counters the last speed reading was taken from; worker-thread only. */
    private var speedTotals: LongArray? = null
    private var speedAtMillis = 0L

    @Volatile
    private var downBytesPerSecond = 0L

    @Volatile
    private var upBytesPerSecond = 0L

    @Volatile
    private var speedKnown = false

    /**
     * The running notification's live rate: the core's cumulative counters read every
     * couple of seconds, the difference turned into bytes per second here. The read
     * takes nothing from the stats loop - both look at the same counters, only
     * [MihomoCore.trafficBytes] hands its share out.
     */
    private val speedSample: Runnable = Runnable {
        if (destroyed || !MihomoCore.isRunning) return@Runnable
        // Nobody is reading the line: the callbacks are pulled on the screen going off,
        // and this is the belt to that suspenders — a sample that slips through while the
        // shade is closed still finds the screen dark and stops here.
        if (!screenOn || !notificationsShown()) return@Runnable
        try {
            worker.execute {
                if (destroyed || !MihomoCore.isRunning) return@execute
                val totals = MihomoCore.totals()
                val now = SystemClock.elapsedRealtime()
                val previous = speedTotals
                if (previous != null) {
                    val elapsed = (now - speedAtMillis).coerceAtLeast(1L)
                    downBytesPerSecond = (totals[0] - previous[0]).coerceAtLeast(0L) * 1_000 / elapsed
                    upBytesPerSecond = (totals[1] - previous[1]).coerceAtLeast(0L) * 1_000 / elapsed
                }
                speedTotals = totals
                speedAtMillis = now
                // The first reading has no interval to divide by yet: it only takes the
                // baseline, and the line shows "0 B/s" until the next one lands.
                speedKnown = true
                mainHandler.post {
                    if (!destroyed && MihomoCore.isRunning) refreshNotification()
                }
                mainHandler.postDelayed(speedSample, SPEED_SAMPLE_MILLIS)
            }
        } catch (_: RejectedExecutionException) {
            // The service is going down; no notification is left to refresh.
        }
    }

    private fun resetSpeed() {
        speedTotals = null
        speedAtMillis = 0L
        downBytesPerSecond = 0L
        upBytesPerSecond = 0L
        // The line stands from the first frame as "0 B/s"; the first sample fills it in.
        speedKnown = true
    }

    /**
     * Starts the rate line's sampler: only for a running tunnel the user can actually
     * look at — the screen on, and the notification allowed to be posted at all. The
     * counters kept climbing while nobody looked, so the first pass takes a fresh
     * baseline instead of handing the shade a rate averaged over the dark hours.
     */
    private fun startSpeedSamples() {
        mainHandler.removeCallbacks(speedSample)
        resetSpeed()
        if (destroyed || !MihomoCore.isRunning || !screenOn || !notificationsShown()) return
        mainHandler.post(speedSample)
    }

    private fun stopSpeedSamples() {
        mainHandler.removeCallbacks(speedSample)
        resetSpeed()
    }

    /**
     * A notification the system would drop on the floor is still a job for this process:
     * building it and asking the manager to post it every two seconds. The manager knows
     * both answers — the app's own switch and the channel's.
     */
    private fun notificationsShown(): Boolean {
        val manager = getSystemService(NotificationManager::class.java) ?: return false
        if (!manager.areNotificationsEnabled()) return false
        val channel = manager.getNotificationChannel(CHANNEL_ID) ?: return true
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun setScreenOn(on: Boolean) {
        if (screenOn == on) return
        screenOn = on
        if (!MihomoCore.isRunning || destroyed) return
        if (on) startSpeedSamples() else stopSpeedSamples()
    }

    /** Follows the screen's own broadcasts for as long as the service lives. */
    private fun startScreenWatch() {
        if (screenReceiver != null) return
        screenOn = getSystemService(PowerManager::class.java)?.isInteractive ?: true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_ON -> setScreenOn(true)
                    Intent.ACTION_SCREEN_OFF -> setScreenOn(false)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        registerReceiver(receiver, filter)
        screenReceiver = receiver
    }

    private fun stopScreenWatch() {
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
    }

    /** Set by the auto-reconnect: the next tunnel outcome — up, or failed — edits the fall notice. */
    @Volatile
    private var announceAutoReconnect = false

    /** Consecutive auto-reconnect answers to foreign-VPN falls; reset by a tunnel that stays up. */
    @Volatile
    private var autoReconnectAttempts = 0

    /**
     * The authorization self-check: prepare() is a pure query, no dialog, and it answers
     * null exactly while this app is the system's VPN of record. A non-null answer while
     * the loop runs means the authorization was pulled out from under us — another app's
     * VPN was granted, or the user revoked in settings — and the ROM never told
     * [onRevoke] about it: the tunnel stands dead with the state machine still calling
     * it up. It falls here instead, the same way: stopped, and said out loud.
     *
     * The same poll asks one more thing the ROM may lie about: whether a VPN *other than
     * this one* now routes this app. The app stands outside its own tunnel (the core's
     * sockets must not loop back in), so a VPN seen carrying us is never ours — another
     * VPN took the system over, and a ROM that grants it without revoking us and keeps
     * prepare() answering null leaves the tunnel just as dead, just as silently. The
     * active network's own transports say it straight, consent or no consent.
     */
    private val authorizationCheck: Runnable = Runnable {
        if (destroyed || !watching) return@Runnable
        worker.execute {
            if (!watching || !MihomoCore.isRunning) return@execute
            // The foreign VPN is asked first: while it holds the system, prepare() keeps
            // answering null on this ROM, and it is our own interface teardown — not the
            // consent — that would take the newcomer down with us.
            val foreign = foreignVpnHoldsTheDefault()
            if (foreign || prepare(this) != null) {
                Log.w(TAG, "The VPN authorization is gone — or another VPN holds the default — and onRevoke never came; stopping")
                val auto = ConnectionStore.autoReconnectFresh(this)
                if (foreign && auto) autoReconnectAttempts++
                // The promise text only while the answer is coming: beyond the cap, the
                // notice states the fall and leaves it to the user's own hand.
                val answering = foreign && auto && autoReconnectAttempts <= AUTO_RECONNECT_ATTEMPT_CAP
                stopVpn(
                    getString(
                        if (answering) R.string.notif_interrupted_auto
                        else R.string.notif_interrupted_revoked,
                    ),
                    keepTun = foreign,
                    reconnectAfter = answering,
                )
            } else {
                // A tunnel that stays up forgives the count: whatever fought it before,
                // this one holds.
                autoReconnectAttempts = 0
                mainHandler.postDelayed(authorizationCheck, authorizationCheckDelay())
            }
        }
    }

    /** The re-ask cadence: a quarter of a minute with the screen on, a full one without. */
    private fun authorizationCheckDelay(): Long =
        if (screenOn) AUTHORIZATION_CHECK_MILLIS else AUTHORIZATION_CHECK_IDLE_MILLIS

    /**
     * Whether a VPN other than this one routes this app's traffic now — the app is
     * excluded from its own tunnel, so a VPN transport on the active network means the
     * carrier is someone else's.
     */
    /**
     * The resolvers the physical network handed out — what the document's `system`
     * nameserver answers with. IPv4 only: the core runs with ipv6 off. Empty when no
     * network is known; the previous list then stays in place.
     */
    private fun systemDnsServers(): List<String> {
        val manager = connectivityManager
            ?: getSystemService(ConnectivityManager::class.java)
            ?: return emptyList()
        val network = upstream ?: manager.activeNetwork ?: return emptyList()
        return manager.getLinkProperties(network)?.dnsServers.orEmpty()
            .filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }
            .distinct()
    }

    @Suppress("DEPRECATION")
    private fun foreignVpnHoldsTheDefault(): Boolean {
        // The service handle falls back to a fresh lookup: the watch outlives the tunnel
        // watch's own teardown, which nulls the cached one.
        val connectivity = connectivityManager
            ?: getSystemService(ConnectivityManager::class.java)
            ?: return false
        val active = connectivity.activeNetwork ?: return false
        val caps = connectivity.getNetworkCapabilities(active) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    /**
     * Watches the network that carries the tunnel, v2rayNG's way: the plain
     * registerDefaultNetworkCallback would report the VPN's own interface as the default
     * network the moment it stands up, so the physical network is requested by its
     * capabilities instead — the request asks for THE default network, not every network
     * that fits (and CHANGE_NETWORK_STATE is what lets it be made).
     */
    private val networkWatch = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val previous = upstream
            upstream = network
            // Declare what carries the VPN: the system's picture of the tunnel — its
            // meteredness above all — follows the real network, not the one that died.
            if (tunInterface != null) setUnderlyingNetworks(arrayOf(network))
            // The new network's resolvers answer for the document's `system` policy now,
            // before the re-dial even starts; a handover must not keep the old router's
            // address for private zones.
            MihomoCore.setSystemDNS(systemDnsServers())
            if (!watchSeeded) {
                // The registration's own first report names the network we started on.
                watchSeeded = true
                return
            }
            // A change — or a network come back from a total loss, the Wi-Fi-only
            // reconnect that never bounces through cellular — hands the core over.
            if (previous != network) scheduleHandover()
        }

        override fun onLost(network: Network) {
            if (network != upstream) return
            upstream = null
        }
    }

    override fun onCreate() {
        super.onCreate()
        // The gomobile runtime makes blocking calls from threads we don't control.
        val policy = StrictMode.ThreadPolicy.Builder().permitAll().build()
        StrictMode.setThreadPolicy(policy)
        MihomoCore.init(this)
        @Suppress("DEPRECATION")
        val observer = object : android.os.FileObserver(filesDir.absolutePath, MOVED_TO or CLOSE_WRITE) {
            override fun onEvent(event: Int, path: String?) {
                if (path == dev.yazwa.nyampy.data.SettingsStore.TILE_SETTINGS_FILE) {
                    mainHandler.post { if (!destroyed && MihomoCore.isRunning) ensureForeground() }
                }
            }
        }
        settingsObserver = observer
        observer.startWatching()
        startScreenWatch()
    }

    override fun onBind(intent: Intent) =
        if (intent.action == SERVICE_INTERFACE) super.onBind(intent) else binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        // Foreground before anything heavy: the start contract requires it within seconds.
        ensureForeground()
        // Always-on restarts from the OS deliver the VpnService interface action, or null.
        val systemVpnStart = intent == null || intent.action == VpnService.SERVICE_INTERFACE
        // The flag read off the file, not this process's prefs cache: the UI wrote it,
        // and the cache never saw that write.
        if (systemVpnStart && !ConnectionStore.autoReconnectFresh(this)) {
            // The system wants its VPN back — the always-on engine's restart, the sticky
            // resurrection after the core process died — but nobody asked for it.
            // Auto-reconnect off: the tunnel stays down, and the alert's Reconnect is
            // the way back by the user's own hand. On, the restart is the auto-reconnect
            // itself: the tunnel comes back at once, wherever it fell.
            Log.i(TAG, "System restart declined: auto-reconnect is off")
            stopVpn(getString(R.string.notif_interrupted_off))
            return START_NOT_STICKY
        }
        val action = if (systemVpnStart) ACTION_CONNECT else intent?.action
        when (action) {
            ACTION_DISCONNECT -> stopVpn()
            else -> startOrReloadVpn()
        }
        return START_STICKY
    }

    override fun onRevoke() {
        // The system took the VPN away (revoked, or another VPN took over): the tunnel
        // falls the way v2rayNG's does — down, now, and said out loud, the alert's
        // Reconnect being the way back. Auto-reconnect on: the fall is answered at once.
        Log.w(TAG, "VPN revoked")
        stopVpn(
            getString(R.string.notif_interrupted_revoked),
            reconnectAfter = ConnectionStore.autoReconnectFresh(this) &&
                ++autoReconnectAttempts <= AUTO_RECONNECT_ATTEMPT_CAP,
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        destroyed = true
        settingsObserver?.stopWatching()
        settingsObserver = null
        commandGeneration.incrementAndGet()
        stopSpeedSamples()
        stopScreenWatch()
        stopTunnelWatch()
        worker.execute {
            MihomoCore.stopLoopWatched()
            closeTun()
            MihomoCore.publish(TunnelStatus(TunnelState.DOWN))
        }
        worker.shutdown()
        delayWorker.shutdown()
        cancelNotification()
    }

    private fun startOrReloadVpn() {
        val serviceStartId = latestStartId
        val generation = commandGeneration.incrementAndGet()
        MihomoCore.publish(TunnelStatus(TunnelState.CONNECTING))
        worker.execute {
            if (generation != commandGeneration.get()) return@execute
            // A queue that reached this task is not a promise it must keep: init can
            // take its time, and the tap that withdrew it must not wait that out.
            if (!MihomoCore.awaitInitCancellable { generation != commandGeneration.get() }) return@execute
            // A new attempt supersedes whatever fall the last one announced.
            cancelAlert()
            try {
                if (prepare(this) != null) {
                    throw SecurityException(getString(R.string.error_vpn_not_authorized))
                }
                val config = CoreConfigFile.readConfig(this)
                    ?: throw IllegalStateException(getString(R.string.error_no_config))
                val connection = ConnectionStore.current(this)
                val appFilter = Triple(connection.perAppEnabled, connection.bypassedApps, connection.bypassLan)
                stopTunnelWatch()
                // A profile switch is a config swap, not a new tunnel: with the same
                // per-app filter and LAN shape the interface stands and only the core's
                // document is replaced — connections re-dial, the VPN never blinks.
                val liveTun = tunInterface
                val reloadInPlace = liveTun != null && MihomoCore.isRunning && tunShape == appFilter
                if (!reloadInPlace) {
                    MihomoCore.stopLoopWatched()
                    closeTun()
                    closeKeptTun()
                    val tun = establishTun(appFilter.first to appFilter.second, appFilter.third)
                        ?: throw IllegalStateException(getString(R.string.error_tun_creation))
                    tunInterface = tun
                    tunShape = appFilter
                }
                val tun = tunInterface
                    ?: throw IllegalStateException(getString(R.string.error_tun_creation))
                MihomoCore.setSystemDNS(systemDnsServers())
                MihomoCore.startLoop(config, tun, CoreConfigFile.snapshot(this)?.localProxy?.authentication.orEmpty())
                    ?.let { throw it }
                if (generation != commandGeneration.get()) return@execute
                // The fd is the tunnel at the OS level the moment the core takes it, but
                // the outbound handshake has not happened yet: a request that lands in
                // that window fails, and some apps take the failure personally — the
                // Google app latches onto "you are offline" and stays there until it is
                // restarted, which reads exactly like a dead tunnel. The session is only
                // announced once a request has come back through it.
                warmUpTunnel(generation)
                if (generation != commandGeneration.get()) return@execute
                MihomoCore.publish(TunnelStatus(TunnelState.UP))
                // The guards ride with the running tunnel: handovers under it re-dial it,
                // and the authorization check catches the revoke a ROM never reports.
                startTunnelWatch()
                mainHandler.removeCallbacks(trafficSample)
                mainHandler.post(trafficSample)
                // The first pass only takes the baseline, so the line is up at once and
                // the first real number lands one interval later.
                startSpeedSamples()
                if (announceAutoReconnect) {
                    announceAutoReconnect = false
                    notifyReconnected()
                }
                ensureForeground()
            } catch (e: Exception) {
                if (generation != commandGeneration.get()) return@execute
                MihomoCore.recordTunnelFailure("Failed to bring the tunnel up", e)
                if (announceAutoReconnect) {
                    // The auto-reconnect's own outcome: the notice that promised the climb
                    // back now says how it ended. Reconnect stays its action — the user's
                    // own hand can try what the automation could not.
                    announceAutoReconnect = false
                    notifyReconnectFailed(describe(e))
                }
                stopTunnelWatch()
                MihomoCore.stopLoopWatched()
                closeTun()
                MihomoCore.publish(TunnelStatus(TunnelState.DOWN, describe(e)))
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(serviceStartId)
            }
        }
    }

    /**
     * [keepTun] is the soft fall — for the foreign-VPN takeover, where this ROM removes
     * the newcomer's VPN together with ours the moment our own interface dies. The
     * interface stands down without dying: nothing routes into it anymore, the core has
     * stopped, only the fd stays, retiring at the next connect or with the process.
     *
     * [reconnectAfter] is auto-reconnect's answer: the moment the fall is finished, the
     * climb back begins — no waiting, the next tunnel goes up at once, and its outcome
     * (up, or failed) is what the fall notice is edited to say.
     */
    private fun stopVpn(interruptionReason: String? = null, keepTun: Boolean = false, reconnectAfter: Boolean = false) {
        val serviceStartId = latestStartId
        val generation = commandGeneration.incrementAndGet()
        // The watch goes first: no handover may schedule behind a stop, and one already
        // waiting must die with it — nothing brings the tunnel back from the dead.
        stopTunnelWatch()
        // A stop retires the fall notice too: the tunnel is down by the user's own hand,
        // not fallen; the next connect is a tap in the app, not a rescue.
        cancelAlert()
        MihomoCore.publish(TunnelStatus(TunnelState.DISCONNECTING))
        worker.execute {
            try {
                stopTunnelWatch()
                MihomoCore.stopLoopWatched()
                if (keepTun) {
                    keptTun = tunInterface
                    tunInterface = null
                } else {
                    closeTun()
                }
            } finally {
                MihomoCore.publish(TunnelStatus(TunnelState.DOWN))
                if (interruptionReason != null) {
                    notifyInterrupted(interruptionReason)
                }
                if (reconnectAfter && generation == commandGeneration.get()) {
                    // The answer the toggle promised: no waiting, the climb back begins
                    // the moment the fall is finished. The outcome edits the notice.
                    Log.i(TAG, "Auto-reconnect: answering the fall at once")
                    announceAutoReconnect = true
                    startOrReloadVpn()
                } else if (generation == commandGeneration.get()) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelfResult(serviceStartId)
                }
            }
        }
    }

    /**
     * Starts the handover's re-dial after the debounce; a watch that stopped meanwhile
     * drops its own timer's callback by the generation check.
     *
     * A handover is not a fall, so the toggle has no word here: the phone carried the
     * tunnel through the switch — the fd stands, the state machine calls the tunnel up —
     * and the re-dial is silent maintenance, not a bring-back. Auto-reconnect is for the
     * phones that strangle the tunnel on their own; on the ones that don't, the tunnel
     * rides on. A foreign VPN's arrival still fires this watch first, its network reading
     * as the new one under the tunnel — the re-dial may chain through the newcomer for a
     * moment, and the authorization poll falls the tunnel properly within seconds of it.
     */
    private fun scheduleHandover() {
        if (destroyed || !watching) return
        val generation = watchGeneration.get()
        pendingHandover?.let { mainHandler.removeCallbacks(it) }
        val handover = Runnable {
            if (generation == watchGeneration.get() && MihomoCore.isRunning) {
                worker.execute { redialCore(generation) }
            }
        }
        pendingHandover = handover
        mainHandler.postDelayed(handover, HANDOVER_DEBOUNCE_MILLIS)
        Log.i(TAG, "The network under the tunnel changed; re-dialing in ${HANDOVER_DEBOUNCE_MILLIS}ms")
    }

    private var pendingHandover: Runnable? = null
    private var settingsObserver: android.os.FileObserver? = null

    /**
     * The handover re-dial itself, v2rayNG's reload: silent — the interface, the
     * notification, the status line all stay, the core loop restarts and every outbound
     * dials on the network that now carries the traffic. The generation check is the
     * ownership check: a watch that stopped between the timer and here drops this, and
     * nothing resurrects a stopped tunnel. A re-dial that cannot mend the tunnel brings
     * it down properly and says so — the alert's Reconnect is the way back.
     */
    private fun redialCore(generation: Int) {
        val serviceStartId = latestStartId
        if (generation != watchGeneration.get() || !MihomoCore.isRunning) return
        try {
            val config = CoreConfigFile.readConfig(this)
                ?: throw IllegalStateException(getString(R.string.error_no_config))
            // mihomo can re-read its document on the live TUN: no need to tear the
            // interface down and build it again — the client's sockets simply re-dial.
            MihomoCore.setSystemDNS(systemDnsServers())
            MihomoCore.startLoop(config, null, CoreConfigFile.snapshot(this)?.localProxy?.authentication.orEmpty())
                ?.let { throw it }
            Log.i(TAG, "The core re-dialed onto the network now under it")
        } catch (e: Exception) {
            MihomoCore.recordTunnelFailure("The handover re-dial failed", e)
            stopTunnelWatch()
            MihomoCore.stopLoopWatched()
            closeTun()
            MihomoCore.publish(TunnelStatus(TunnelState.DOWN, describe(e)))
            notifyInterrupted(describe(e))
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(serviceStartId)
        }
    }

    /**
     * Begins the guards that ride with the running tunnel: the network watch that hands
     * the core over, and the authorization self-check that catches the revoke a ROM
     * never reports. Idempotent.
     */
    private fun startTunnelWatch() {
        if (watching) return
        val connectivity = getSystemService(ConnectivityManager::class.java) ?: return
        connectivityManager = connectivity
        watching = true
        upstream = null
        watchSeeded = false
        try {
            connectivity.requestNetwork(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
                    .build(),
                networkWatch,
            )
            mainHandler.removeCallbacks(authorizationCheck)
            mainHandler.postDelayed(authorizationCheck, authorizationCheckDelay())
        } catch (e: Exception) {
            watching = false
            connectivityManager = null
            Log.w(TAG, "Requesting the default network failed; handovers go unwatched", e)
        }
    }

    /**
     * Stops the guards: the pending re-dial and the authorization check die with their
     * timers, the generation moves so a re-dial already on the worker drops, and the
     * tracked network is forgotten. Idempotent, and safe from every teardown path.
     */
    private fun stopTunnelWatch() {
        // Only the guards' own messages: a blanket removeCallbacksAndMessages(null) also
        // kills the traffic sampler and the notification posts that share this handler.
        mainHandler.removeCallbacks(authorizationCheck)
        pendingHandover?.let { mainHandler.removeCallbacks(it) }
        watchGeneration.incrementAndGet()
        upstream = null
        watchSeeded = false
        connectivityManager = null
        if (!watching) return
        watching = false
        try {
            getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(networkWatch)
        } catch (_: Exception) {
            // The system already forgot the callback — the watch is down either way.
        }
    }

    private fun establishTun(appFilter: Pair<Boolean, Set<String>>, bypassLan: Boolean): ParcelFileDescriptor? {
        // IPv4 only. An IPv6 address on the tun hands every app a second family to reach
        // the internet by, and the ones that latch onto it — the Google app above all —
        // hang on destinations their own DNS resolved to AAAA while everything else
        // quietly falls back to v4. The browser copes, the Google app declares itself
        // offline and stays there. Other clients default to a v4-only tun for this very
        // reason; the core's own document is `ipv6: false` already, so nothing is lost.
        val builder = Builder()
            .setMtu(TUN_MTU)
            .addAddress(TUN_ADDRESS, TUN_PREFIX)
            .apply {
                if (bypassLan) {
                    ROUTED_IP_BLOCKS.forEach { (address, prefix) -> addRoute(address, prefix) }
                } else {
                    addRoute("0.0.0.0", 0)
                }
            }
            .addDnsServer("1.1.1.1")
            .addDnsServer("8.8.8.8")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        // The core's own sockets must not route back into the tunnel: the app package is
        // excluded from the VPN, and the UI reaches the core's local socks inbound over
        // loopback instead (v2rayNG's arrangement, and every tun-based client's).
        try {
            builder.addDisallowedApplication(packageName)
        } catch (e: PackageManager.NameNotFoundException) {
            Log.wtf(TAG, "Own package not found", e)
        }
        // The per-app bypass: packages the user pulled out of the tunnel, the list's own
        // master switch permitting. Read straight off disk — this process's cached copy
        // goes stale the moment the UI writes.
        if (appFilter.first) {
            appFilter.second.forEach { pkg ->
                try {
                    builder.addDisallowedApplication(pkg)
                } catch (e: PackageManager.NameNotFoundException) {
                    Log.w(TAG, "Bypassed app not found: $pkg")
                }
            }
        }
        return builder.establish()
    }

    /**
     * Whether the tunnel actually passes traffic yet: a real request through the proxy
     * the core just started, retried until it answers or the budget is spent. A dead
     * node wastes the budget and is still announced — the user's own hand can then see
     * it is dead through the ping chip, which is better than a tunnel that claims to be
     * up and silently blackholes every app.
     */
    private fun warmUpTunnel(generation: Int) {
        val url = ConnectionStore.current(this).delayTestUrl
        val deadline = System.currentTimeMillis() + WARM_UP_BUDGET_MILLIS
        while (true) {
            // The promise was withdrawn while it was being kept: the wait ends here,
            // and the stop that queued behind this task finds nothing to undo.
            if (generation != commandGeneration.get()) return
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) break
            // One probe is bounded by a slice: a dead node still costs the budget once,
            // but no single request can hold the worker (and a cancel) for all of it.
            val slice = remaining.coerceAtMost(WARM_UP_SLICE_MILLIS)
            if (MihomoCore.measureLiveDelay(url, timeoutMillis = slice) >= 0) return
            if (Thread.currentThread().isInterrupted) return
        }
        Log.w(TAG, "Warm-up: the tunnel answered nothing within $WARM_UP_BUDGET_MILLIS ms")
    }

    private fun closeTun() {
        try {
            tunInterface?.close()
        } catch (_: Exception) {
        }
        tunInterface = null
        tunShape = null
    }

    /** Retires the interface a soft fall left standing; its teardown is ours to own. */
    private fun closeKeptTun() {
        try {
            keptTun?.close()
        } catch (_: Exception) {
        }
        keptTun = null
    }

    private fun describe(e: Exception): String =
        e.message ?: getString(R.string.error_unknown)

    private fun ensureForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_vpn),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                description = getString(R.string.notif_channel_vpn_desc)
            },
        )
        startForeground(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val intent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val status = MihomoCore.currentStatus()
        // The system prints the app's name above the notification already, so the title
        // is just the state and the line under it the live rate: no hop, no duplicates.
        val state = when (status.state) {
            TunnelState.UP -> getString(R.string.notif_connected)
            TunnelState.CONNECTING -> getString(R.string.notif_connecting)
            else -> getString(R.string.notif_disconnected)
        }
        val title = state
        // While the tunnel runs, the line under the title is the live rate.
        val speed = if (speedKnown) {
            getString(R.string.notif_speed, formatRate(downBytesPerSecond), formatRate(upBytesPerSecond))
        } else {
            null
        }
        val showSpeed = status.state == TunnelState.UP && speed != null
        val text = if (showSpeed) speed else null
        // The notification's own off switch: the same disconnect path the app and the QS
        // tile take, without opening anything.
        val disconnect = PendingIntent.getService(
            this,
            1,
            Intent(this, NyampyVpnService::class.java).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
        builder
            .setSmallIcon(R.drawable.ic_tile_on)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(intent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (status.state == TunnelState.UP) {
            // The uptime lives where the posted time usually sits: a chronometer the
            // system itself runs from the moment the tunnel came up — it ticks on its
            // own, no re-posting round needed.
            builder.setWhen(MihomoCore.upSince()).setUsesChronometer(true)
        } else {
            builder.setShowWhen(false)
        }
        if (status.state == TunnelState.UP || status.state == TunnelState.CONNECTING) {
            builder.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_power),
                    getString(R.string.notif_action_disconnect),
                    disconnect,
                ).build(),
            )
        }
        return builder.build()
    }

    private fun cancelNotification() {
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    /** Re-posts the running notification in place: the speed line changes, nothing else. */
    private fun refreshNotification() {
        // A notification the system is not allowed to show is not built at all: the
        // sampler already asks, and the tile's own settings write lands here too.
        if (!notificationsShown()) return
        try {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification())
        } catch (e: Exception) {
            Log.w(TAG, "Notification refresh failed", e)
        }
    }

    /**
     * The fall notice: the tunnel stood and fell — another VPN took the tunnel away, or a
     * handover's re-dial could not bring it back — and the line under the title says which.
     * Reconnect is the row's action: the connect path in one tap, no app opening. Its own
     * channel, one that speaks, unlike the running service's silent one; a stop or a new
     * connect attempt retires it.
     */
    private fun notifyInterrupted(reason: String) =
        postFallNotice(R.string.notif_interrupted_title, reason)

    /**
     * The one notice the fall's whole story is told in, one page at a time: the fall
     * itself first, then the climb back's outcome — the title is the page, the reason
     * rides under it. Reconnect carries the row, and Disconnect anyway sits beside it —
     * the visitor's way out, for the user handing the VPN slot to another client:
     * whatever is climbing is stopped, the notice retires, the slot stands free. Both
     * row intents are foreground-service ones: the service is often already gone by the
     * time a row is tapped, and only the foreground kind may be started from that far
     * in the background — the disconnect command turns around and stops before anything
     * is seen.
     */
    private fun postFallNotice(titleRes: Int, reason: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        ensureAlertChannel(manager)
        val reconnect = PendingIntent.getForegroundService(
            this,
            2,
            Intent(this, NyampyVpnService::class.java).setAction(ACTION_CONNECT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val disconnectAnyway = PendingIntent.getForegroundService(
            this,
            3,
            Intent(this, NyampyVpnService::class.java).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            ALERT_NOTIFICATION_ID,
            Notification.Builder(this, ALERT_CHANNEL_ID)
                // The fall's own glyph: the disconnected state's, not the running
                // service's — the banner says what is, not what was.
                .setSmallIcon(R.drawable.ic_tile_off)
                .setContentTitle(getString(titleRes))
                .setContentText(reason)
                .setContentIntent(reconnect)
                .setAutoCancel(true)
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_power),
                        getString(R.string.notif_action_reconnect),
                        reconnect,
                    ).build(),
                )
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_close),
                        getString(R.string.notif_action_disconnect_anyway),
                        disconnectAnyway,
                    ).build(),
                )
                .build(),
        )
    }

    /** Retires the fall notice: a stop by the user's own hand, or a new attempt. */
    private fun cancelAlert() {
        getSystemService(NotificationManager::class.java)?.cancel(ALERT_NOTIFICATION_ID)
    }

    /**
     * The speaking channel itself: a fall is worth interrupting the screen for, so the
     * importance is HIGH — heads-up, the banner over whatever the user is doing. A
     * channel already on the device keeps its importance forever, though, so one left
     * quieter by an older build is deleted and recreated loud.
     */
    private fun ensureAlertChannel(manager: NotificationManager) {
        val existing = manager.getNotificationChannel(ALERT_CHANNEL_ID)
        if (existing != null && existing.importance < NotificationManager.IMPORTANCE_HIGH) {
            manager.deleteNotificationChannel(ALERT_CHANNEL_ID)
        }
        manager.createNotificationChannel(
            NotificationChannel(
                ALERT_CHANNEL_ID,
                getString(R.string.notif_channel_alerts),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                setShowBadge(false)
                description = getString(R.string.notif_channel_alerts_desc)
            },
        )
    }

    /**
     * The recovery edit: the fall notice becomes its own answer — restored, the on glyph,
     * the tunnel standing. Same slot as the fall it answers: one notification, telling
     * the story's current page.
     */
    private fun notifyReconnected() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        ensureAlertChannel(manager)
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            ALERT_NOTIFICATION_ID,
            Notification.Builder(this, ALERT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_tile_on)
                .setContentTitle(getString(R.string.notif_reconnected_title))
                .setContentText(getString(R.string.notif_reconnected_text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    /**
     * The failure edit: the climb back did not land, and the notice says so — the error
     * in the fall's own seat, everything else the fall notice already was.
     */
    private fun notifyReconnectFailed(reason: String) =
        postFallNotice(R.string.notif_reconnect_failed_title, reason)
}
