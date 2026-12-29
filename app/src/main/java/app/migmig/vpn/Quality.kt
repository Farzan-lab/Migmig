package app.migmig.vpn

/**
 * Decides when a connection has become slow. The limit is relative: 400 ms can be normal in one
 * country and bad in another, so each route is compared with its own good times.
 */
class Quality(firstPing: Long) {
    var usual = firstPing.toDouble()
        private set
    private var bad = 0

    enum class Verdict { GOOD, SUSPECT, SLOW }

    fun add(ms: Long): Verdict {
        if (ms > usual * 2 && ms - usual > 250) {
            bad++
            return if (bad >= 2) Verdict.SLOW else Verdict.SUSPECT
        }
        bad = 0
        // Falls at once, rises slowly, so it follows a lasting change of the network.
        usual = minOf(ms.toDouble(), usual * 1.02)
        return Verdict.GOOD
    }

    companion object {
        /** Reads one route's received bytes from the core's counters: "tag,direction,value;…". */
        fun bytesThrough(stats: String, route: String): Long =
            stats.split(';').map { it.split(',') }
                .filter { it.size == 3 && it[0] == route && it[1] == "downlink" }
                .sumOf { it[2].toLongOrNull() ?: 0 }

        /** The fastest other route, if it is clearly faster than the current one. */
        fun better(times: Map<Int, Long>, current: Int, factor: Double): Int? {
            val now = times[current] ?: return null
            val best = times.filterKeys { it != current }.minByOrNull { it.value } ?: return null
            return best.key.takeIf { best.value < now * factor }
        }
    }
}
