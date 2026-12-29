package app.migmig.vpn

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.VpnService
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.telephony.TelephonyManager
import app.migmig.vpn.VpnState.Phase
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID

/**
 * Owns the tunnel. All work runs on one background thread, so the screen never blocks.
 * To keep the phone cool there is no polling while the screen is off.
 */
class MigVpnService : VpnService(), CoreCallbackHandler {
    private lateinit var thread: HandlerThread
    private lateinit var engine: Handler
    private lateinit var store: Store
    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }

    // Used only on the engine thread.
    private var core: CoreController? = null
    private var tun: ParcelFileDescriptor? = null
    private var profile: Profile? = null
    @Volatile private var proxy: LocalProxy? = null
    private var active = 0
    private var failures = 0
    private var lastCheck = 0L
    private var running = false
    @Volatile private var connectedSince = 0L
    private var quality: Quality? = null
    private var nextSearch = 0L
    @Volatile private var searching = false
    private var keepCore = false
    @Volatile private var lastStartId = 0

    @Volatile private var stopping = false
    @Volatile private var racer: Racer? = null
    @Volatile private var network: Network? = null

    private val connectTask = Runnable { guarded { connect() } }
    private val checkTask = Runnable { guarded { check() } }

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        thread = HandlerThread("migmig").apply { start() }
        engine = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_STOP) {
            shutdown(null)
            return START_NOT_STICKY
        }
        // Any other start (button, restart by the system, "Always-on VPN") means: connect.
        stopping = false
        VpnState.set(Phase.CONNECTING)
        Compat.foreground(this, NOTE_ID, note())
        engine.post { guarded { begin() } }
        return START_STICKY
    }

    private fun begin() {
        profile = store.profile
        if (profile == null) return shutdown(getString(R.string.err_no_code))
        if (!running) {
            running = true
            Compat.watchDefaultNetwork(cm, networkCallback)
            registerReceiver(screenReceiver, IntentFilter(Intent.ACTION_SCREEN_ON))
        }
        reconnect(0)
    }

    private fun reconnect(delayMs: Long, keep: Boolean = false) {
        keepCore = keep
        engine.removeCallbacks(connectTask)
        engine.removeCallbacks(checkTask)
        engine.postDelayed(connectTask, delayMs)
    }

    // ---------- connecting ----------

    private fun connect() {
        val p = profile ?: return
        VpnState.set(if (failures == 0) Phase.CONNECTING else Phase.RETRYING)
        showNote()
        openTun()
        val keep = keepCore && core != null
        keepCore = false

        val key = networkKey()
        val pinned = p.routes.indexOfFirst { it.id == store.pinned }
        // A route chosen by hand comes alone at first. If it does not work, being online matters more.
        val alone = pinned >= 0 && failures == 0
        val order = if (alone) listOf(pinned) else {
            val best = if (pinned >= 0) pinned else p.routes.indexOfFirst { it.id == store.bestRoute(key) }
            p.routes.indices.sortedByDescending { it == if (keep) active else best }
        }

        // The tunnel starts on the best guess at once; the race confirms it or finds a better one.
        // After a silent check the core stays: a restart would cut downloads that are only slow.
        if (!keep || order[0] != active) startCore(p, order[0])
        // On a new network nothing is known yet, so all routes start almost together.
        val known = pinned >= 0 || store.bestRoute(key) != null
        val r = Racer(staggerMs = if (known) 1500 else 400, limitMs = if (alone) 20_000 else 90_000).also { racer = it }
        if (stopping) return
        val px = proxy!!
        val win = r.race(order, late = lifelines(p) - order[0], onSlow = ::showSlow) { i, ms, onOpen -> px.ping(CoreConfig.user(i), ms, onOpen) }
        racer = null
        if (stopping || r.cancelled) return // cancelled: the network callback starts a new attempt
        if (win == null) return onAllFailed()

        if (win.route != active) startCore(p, win.route)
        failures = 0
        lastCheck = SystemClock.elapsedRealtime()
        if (pinned < 0 && !p.routes[win.route].last && !store.isTuned(key)) store.setBestRoute(key, p.routes[win.route].id)
        VpnState.set(Phase.CONNECTED, p.routes[win.route].name, win.ms)
        if (connectedSince == 0L) connectedSince = System.currentTimeMillis()
        showNote()
        scheduleCheck()
        updateProfile(viaTunnel = true)
        quality = Quality(win.ms)
        // Measuring real speed costs 400 KB per route. On weak internet that would block the user for minutes.
        if (win.ms < WEAK_MS) optimize(slow = false)
    }

    private fun lifelines(p: Profile) = p.routes.indices.filter { p.routes[it].last }.toSet()

    /** The first answer takes long: say so, instead of showing "connecting" for half a minute. */
    private fun showSlow() {
        if (stopping || network == null) return
        VpnState.set(Phase.RETRYING)
        showNote()
    }

    // ---------- finding a faster route while connected ----------

    /**
     * Looks for a faster route next to the running connection, which goes on undisturbed.
     * [slow] is true when the ping went up; false for the regular measurement every few hours.
     */
    private fun optimize(slow: Boolean) {
        val p = profile ?: return
        val px = proxy ?: return
        val key = networkKey()
        if (p.routes[active].last) return leaveLifeline(p, px)
        if (searching || p.routes.size < 2 || p.routes.any { it.id == store.pinned }) return
        val now = SystemClock.elapsedRealtime()
        if (if (slow) now < nextSearch else store.isTuned(key)) return
        nextSearch = now + SEARCH_PAUSE_MS
        searching = true
        val current = active
        Thread {
            try {
                fun alive() = !stopping && proxy === px
                fun measure(routes: List<Int>, run: (Int) -> Long): Map<Int, Long> {
                    val times = HashMap<Int, Long>()
                    for (i in routes) if (alive()) runCatching { run(i) }.onSuccess { times[i] = it }
                    return times
                }
                if (!slow) Thread.sleep(5_000) // the first pages of the user come first
                var routes = (listOf(current) + p.routes.indices.filter { it != current && !p.routes[it].last }).take(6)
                if (slow) {
                    // Cheap test first: only pings, best of two.
                    val pings = measure(routes) { i -> minOf(px.ping(CoreConfig.user(i), PATIENT_MS), px.ping(CoreConfig.user(i), PATIENT_MS)) }
                    val other = Quality.better(mapOf(current to PATIENT_MS.toLong()) + pings, current, 0.6) ?: return@Thread
                    if ((pings[current] ?: Long.MAX_VALUE) > WEAK_MS) { // too weak for downloads: the ping decides
                        engine.post { guarded { if (alive() && VpnState.phase == Phase.CONNECTED) switchTo(p, other) } }
                        return@Thread
                    }
                    routes = listOf(current, other)
                }
                // A low ping can hide a throttled route, so real speed decides.
                val speeds = measure(routes) { px.timeDownload(CoreConfig.user(it)) }
                if (!alive() || current !in speeds) return@Thread
                val pick = Quality.better(speeds, current, if (slow) 0.95 else 0.75)
                engine.post { if (alive()) store.setTuned(key, p.routes[pick ?: current].id) }
                if (pick == null || !waitForQuiet(::alive) && !slow) return@Thread
                engine.post { guarded { if (alive() && VpnState.phase == Phase.CONNECTED) switchTo(p, pick) } }
            } finally {
                searching = false
            }
        }.start()
    }

    /** The lifeline only carries messages, so look for a normal route again and again, next to it. */
    private fun leaveLifeline(p: Profile, px: LocalProxy) {
        val normal = p.routes.indices.filter { !p.routes[it].last }
        val now = SystemClock.elapsedRealtime()
        if (searching || normal.isEmpty() || now < nextSearch) return
        nextSearch = now + LIFELINE_PAUSE_MS
        searching = true
        Thread {
            try {
                val win = Racer(limitMs = 40_000, againMs = 20_000).race(normal) { i, ms, onOpen -> px.ping(CoreConfig.user(i), ms, onOpen) }
                if (win != null) engine.post {
                    guarded { if (!stopping && proxy === px && VpnState.phase == Phase.CONNECTED) switchTo(p, win.route) }
                }
            } finally {
                searching = false
            }
        }.start()
    }

    /** Changing the route restarts open connections, so wait up to a minute for a pause in the traffic. */
    private fun waitForQuiet(alive: () -> Boolean): Boolean {
        val uid = android.os.Process.myUid()
        var before = TrafficStats.getUidRxBytes(uid)
        repeat(30) {
            Thread.sleep(2_000)
            if (!alive()) return false
            val now = TrafficStats.getUidRxBytes(uid)
            if (now - before < 30_000) return true
            before = now
        }
        return false
    }

    private fun switchTo(p: Profile, route: Int) {
        startCore(p, route)
        quality = null // the new route gets its own normal value
        VpnState.set(Phase.CONNECTED, p.routes[route].name, VpnState.ping)
        showNote()
        engine.removeCallbacks(checkTask)
        engine.postDelayed(checkTask, 1_000) // proves that the new route works, or reconnects
    }

    private fun onAllFailed() {
        failures++
        VpnState.set(if (network == null) Phase.NO_NETWORK else Phase.RETRYING)
        connectedSince = 0
        showNote()
        // All servers may be blocked. A signed update can still bring new ones.
        if (network == null) return // the network callback reconnects
        if (failures % 3 == 1) updateProfile(viaTunnel = false)
        // The search itself was long, so the pause can be short while the user is looking at the phone.
        // The core stays for two more searches: half-open connections in it may still succeed.
        val awake = getSystemService(PowerManager::class.java).isInteractive
        reconnect((2_000L shl minOf(failures - 1, 5)).coerceAtMost(if (awake) 10_000 else 60_000), keep = failures % 3 != 0)
    }

    private fun openTun() {
        if (tun != null) return
        val b = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(CoreConfig.MTU)
            .addAddress("172.19.0.1", 30)
            .addAddress("fd6d:6967::1", 126)
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0) // IPv6 is captured too, so it cannot leak around the tunnel.
            .addDnsServer("172.19.0.2")
            .addDisallowedApplication(packageName) // the core's own traffic must not loop back
        Compat.notMetered(b)
        tun = b.establish() ?: throw IllegalStateException(getString(R.string.err_permission))
    }

    private fun startCore(p: Profile, route: Int) {
        stopCore()
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val pass = UUID.randomUUID().toString()
        proxy = LocalProxy(port, pass)
        active = route
        Libv2ray.initCoreEnv(filesDir.path, "")
        core = Libv2ray.newCoreController(this).also {
            it.startLoop(CoreConfig.build(p, route, port, pass), tun!!.fd)
        }
    }

    private fun stopCore() {
        core?.let { runCatching { it.stopLoop() } }
        core = null
    }

    // ---------- staying connected ----------

    private fun scheduleCheck(delayMs: Long = CHECK_MS) {
        engine.removeCallbacks(checkTask)
        if (getSystemService(PowerManager::class.java).isInteractive) engine.postDelayed(checkTask, delayMs)
    }

    private fun check() {
        if (VpnState.phase != Phase.CONNECTED) return
        val px = proxy ?: return
        lastCheck = SystemClock.elapsedRealtime()
        received() // from here on the counter counts from zero
        val r = Racer(limitMs = CHECK_LIMIT_MS, againMs = 4_000).also { racer = it }
        if (stopping) return
        val win = r.race(listOf(active)) { i, ms, onOpen -> px.ping(CoreConfig.user(i), ms, onOpen) }
        racer = null
        if (stopping || r.cancelled || VpnState.phase != Phase.CONNECTED) return
        if (win == null) {
            // A full line makes the check late too. Data that still arrives proves that the route works.
            if (received() > ALIVE_BYTES) return scheduleCheck(20_000)
            return reconnect(0, keep = true)
        }
        VpnState.set(Phase.CONNECTED, VpnState.route, win.ms)
        val q = quality ?: Quality(win.ms).also { quality = it }
        val verdict = q.add(win.ms)
        scheduleCheck(if (verdict == Quality.Verdict.SUSPECT) 8_000 else CHECK_MS)
        if (win.ms < WEAK_MS || verdict == Quality.Verdict.SLOW || profile?.routes?.get(active)?.last == true) optimize(slow = verdict == Quality.Verdict.SLOW)
    }

    /** Bytes that came through the active route since the last call. Direct (.ir) traffic does not count. */
    private fun received(): Long = runCatching { Quality.bytesThrough(core!!.queryAllOutboundTrafficStats(), CoreConfig.user(active)) }.getOrDefault(0)

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            engine.post {
                if (VpnState.phase == Phase.CONNECTED && SystemClock.elapsedRealtime() - lastCheck > 30_000) {
                    engine.removeCallbacks(checkTask)
                    engine.post(checkTask)
                }
            }
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        private var seen = false

        override fun onAvailable(n: Network) {
            val changed = n != network && (seen || VpnState.phase == Phase.NO_NETWORK)
            seen = true
            network = n
            // Wi-Fi <-> mobile data: old connections are dead, so start again right away.
            if (changed && !stopping) {
                racer?.cancel()
                engine.post {
                    failures = 0
                    reconnect(500)
                }
            }
        }

        override fun onLost(n: Network) {
            if (n != network) return
            network = null
            if (!stopping) {
                racer?.cancel() // nothing can answer now; onAvailable starts again
                VpnState.set(Phase.NO_NETWORK)
                connectedSince = 0
                showNote()
                engine.post { engine.removeCallbacks(checkTask) }
            }
        }
    }

    /** Mobile operators filter differently, so the best route is remembered for each one. */
    private fun networkKey(): String {
        val caps = network?.let { cm.getNetworkCapabilities(it) }
        return if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true)
            "cell-" + getSystemService(TelephonyManager::class.java).networkOperator
        else "other"
    }

    // ---------- server list updates ----------

    /** Downloads on its own thread, so a slow network never delays "disconnect". */
    private fun updateProfile(viaTunnel: Boolean) {
        val p = profile ?: return
        val now = System.currentTimeMillis()
        if (p.updateUrls.isEmpty() || viaTunnel && now - store.lastUpdateCheck in 0 until UPDATE_MS) return
        val px = proxy ?: return
        val user = CoreConfig.user(active)
        Thread {
            for (url in p.updateUrls) {
                if (stopping) break
                try {
                    val fresh = p.openUpdate(if (viaTunnel) px.fetch(user, url) else LocalProxy.fetchDirect(url))
                    engine.post { guarded { applyUpdate(p, fresh, now) } }
                    break
                } catch (_: Exception) {
                    // Try the next address.
                }
            }
        }.start()
    }

    private fun applyUpdate(old: Profile, fresh: Profile?, checkedAt: Long) {
        store.lastUpdateCheck = checkedAt
        // Skip if nothing is new, or if the user entered another code meanwhile.
        if (fresh == null || store.profile?.json?.toString() != old.json.toString()) return
        store.profile = fresh
        store.forgetRoutes()
        profile = fresh
        failures = 0
        reconnect(0)
    }

    // ---------- stopping ----------

    private fun guarded(block: () -> Unit) {
        if (stopping) return
        try {
            block()
        } catch (e: Exception) {
            shutdown(getString(R.string.err_start, e.message ?: e.javaClass.simpleName))
        }
    }

    private fun shutdown(error: String?) {
        if (stopping) return
        stopping = true
        racer?.cancel()
        VpnState.set(Phase.OFF, error = error)
        connectedSince = 0
        engine.post {
            if (!stopping) return@post // connected again in the meantime
            release()
            stopForeground(true)
            stopSelf(lastStartId)
        }
    }

    private fun release() {
        engine.removeCallbacksAndMessages(null)
        if (running) {
            running = false
            runCatching { cm.unregisterNetworkCallback(networkCallback) }
            runCatching { unregisterReceiver(screenReceiver) }
        }
        stopCore()
        runCatching { tun?.close() }
        tun = null
        failures = 0
    }

    /** The user turned the VPN off in Android settings, or started another VPN app. */
    override fun onRevoke() = shutdown(null)

    override fun onDestroy() {
        stopping = true
        racer?.cancel()
        engine.post { release() }
        thread.quitSafely()
        if (VpnState.phase != Phase.OFF) VpnState.set(Phase.OFF)
        super.onDestroy()
    }

    // ---------- notification and core callbacks ----------

    /** Always shows the real state: what is happening, which route, and how long it has been connected. */
    private fun note(): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 1, Intent(this, MigVpnService::class.java).setAction(ACTION_STOP), flags)
        val phase = VpnState.phase
        val on = phase == Phase.CONNECTED
        val since = connectedSince
        return Compat.notification(this)
            .setSmallIcon(if (on) R.drawable.ic_stat else R.drawable.ic_stat_wait)
            .setColor(getColor(if (on) R.color.go else R.color.lane))
            .setContentTitle(
                getString(
                    when (phase) {
                        Phase.CONNECTED -> R.string.connected
                        Phase.RETRYING -> R.string.retrying
                        Phase.NO_NETWORK -> R.string.no_network
                        else -> R.string.connecting
                    },
                ),
            )
            .setContentText(
                when (phase) {
                    Phase.CONNECTED -> getString(R.string.note_route, VpnState.route)
                    Phase.RETRYING -> getString(R.string.note_retrying)
                    Phase.NO_NETWORK -> getString(R.string.no_network_hint)
                    else -> null
                },
            )
            .setShowWhen(on && since > 0)
            .setWhen(since)
            .setUsesChronometer(on && since > 0)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.disconnect), stop).build())
            .build()
    }

    private fun showNote() {
        if (!stopping) getSystemService(NotificationManager::class.java).notify(NOTE_ID, note())
    }

    override fun startup(): Long = 0
    override fun shutdown(): Long = 0
    override fun onEmitStatus(code: Long, message: String?): Long = 0

    companion object {
        const val ACTION_STOP = "app.migmig.vpn.STOP"
        private const val NOTE_ID = 1
        private const val CHECK_MS = 60_000L
        private const val CHECK_LIMIT_MS = 30_000L
        private const val WEAK_MS = 2_500L
        private const val LIFELINE_PAUSE_MS = 2 * 60_000L
        private const val PATIENT_MS = 15_000
        private const val ALIVE_BYTES = 8_000L
        private const val SEARCH_PAUSE_MS = 5 * 60_000L
        private const val UPDATE_MS = 12 * 3600_000L

        fun start(c: Context) = Compat.startService(c, Intent(c, MigVpnService::class.java))
        fun stop(c: Context) {
            c.startService(Intent(c, MigVpnService::class.java).setAction(ACTION_STOP))
        }
    }
}
