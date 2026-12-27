package app.migmig.vpn

import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Tries routes with a head start for the first one. The next route starts after [staggerMs], or at once
 * when a route fails. The first route that really reaches the internet wins.
 */
class Racer(private val staggerMs: Long = 1500, private val timeoutMs: Int = 9000) {
    class Win(val route: Int, val ms: Long)

    @Volatile var cancelled = false
        private set
    private val sockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()

    fun cancel() {
        cancelled = true
        closeAll()
    }

    fun race(order: List<Int>, ping: (route: Int, timeoutMs: Int, onOpen: (Socket) -> Unit) -> Long): Win? {
        val results = LinkedBlockingQueue<Result<Win>>()
        val pool = Executors.newCachedThreadPool()
        var next = 0
        var running = 0
        try {
            while (!cancelled) {
                if (next < order.size) {
                    val r = order[next++]
                    running++
                    pool.execute { results.offer(runCatching { Win(r, ping(r, timeoutMs) { s -> track(s) }) }) }
                } else if (running == 0) {
                    return null
                }
                val wait = if (next < order.size) staggerMs else timeoutMs + 2000L
                val done = results.poll(wait, TimeUnit.MILLISECONDS)
                if (done == null) {
                    if (next >= order.size) return null
                    continue
                }
                running--
                done.getOrNull()?.let { return it }
            }
            return null
        } finally {
            closeAll()
            pool.shutdownNow()
        }
    }

    private fun track(s: Socket) {
        sockets += s
        if (cancelled) s.close()
    }

    private fun closeAll() = sockets.forEach { runCatching { it.close() } }
}
