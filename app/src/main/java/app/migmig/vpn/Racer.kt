package app.migmig.vpn

import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Tries routes with a head start for the first one. The next route starts after [staggerMs], or at once
 * when a route fails. The first route that really reaches the internet wins.
 *
 * On weak internet an answer can take a minute. So a running attempt is never given up before
 * [limitMs]; when it is silent for [againMs], a second one starts next to it, in case the first got lost.
 */
class Racer(private val staggerMs: Long = 1500, private val limitMs: Long = 90_000, private val againMs: Long = 9_000) {
    class Win(val route: Int, val ms: Long)

    private class Lane(val route: Int, val late: Boolean, var startAt: Long) {
        var running = 0
        var fails = 0
        var started = false
    }

    @Volatile var cancelled = false
        private set
    private val sockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()

    fun cancel() {
        cancelled = true
        closeAll()
    }

    /** Routes in [late] start only after [LATE_MS]. [onSlow] is called once if there is no answer after [SLOW_MS]. */
    fun race(
        order: List<Int>,
        late: Set<Int> = emptySet(),
        onSlow: () -> Unit = {},
        ping: (route: Int, timeoutMs: Int, onOpen: (Socket) -> Unit) -> Long,
    ): Win? {
        val results = LinkedBlockingQueue<Pair<Lane, Win?>>()
        val pool = Executors.newCachedThreadPool()
        val begin = now()
        val lanes = order.mapIndexed { i, r -> Lane(r, r in late, begin + if (r in late) LATE_MS else i * staggerMs) }
        var slowTold = false
        try {
            while (!cancelled) {
                val t = now()
                val left = begin + limitMs - t
                if (left <= 0) return null
                if (!slowTold && t - begin >= SLOW_MS) {
                    slowTold = true
                    onSlow()
                }
                for (l in lanes) if (l.startAt <= t && l.running < 2) {
                    l.running++
                    l.started = true
                    l.startAt = t + againMs
                    pool.execute {
                        results.offer(l to runCatching { Win(l.route, ping(l.route, left.toInt()) { s -> track(s) }) }.getOrNull())
                    }
                }
                var wait = lanes.filter { it.running < 2 }.minOfOrNull { it.startAt - t } ?: left
                if (!slowTold) wait = minOf(wait, begin + SLOW_MS - t)
                val (lane, win) = results.poll(wait.coerceIn(1, left), TimeUnit.MILLISECONDS) ?: continue
                if (win != null) return win
                lane.running--
                // Refused: try again soon, but with growing pauses. Another route may start right away.
                if (lane.running == 0) lane.startAt = now() + (1_000L shl minOf(lane.fails++, 3))
                lanes.firstOrNull { !it.started && !it.late }?.startAt = 0
            }
            return null
        } finally {
            closeAll()
            pool.shutdownNow()
        }
    }

    private fun now() = System.nanoTime() / 1_000_000

    private fun track(s: Socket) {
        sockets += s
        if (cancelled) s.close()
    }

    private fun closeAll() = sockets.forEach { runCatching { it.close() } }

    companion object {
        const val SLOW_MS = 8_000L
        const val LATE_MS = 12_000L
    }
}
