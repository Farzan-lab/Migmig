package app.migmig.vpn

import android.content.Context

/** App-private storage. Backups are off, so the invite code does not leave the phone. */
class Store(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("migmig", Context.MODE_PRIVATE)

    var profile: Profile?
        get() = p.getString("profile", null)?.let { runCatching { Profile.parse(it) }.getOrNull() }
        set(v) = p.edit().putString("profile", v?.json?.toString()).apply()

    /** Route id chosen by the user, or null for automatic. */
    var pinned: String?
        get() = p.getString("pinned", null)
        set(v) = p.edit().putString("pinned", v).apply()

    var lastLook: Int
        get() = p.getInt("look", -1)
        set(v) = p.edit().putInt("look", v).apply()

    var lastUpdateCheck: Long
        get() = p.getLong("checked", 0)
        set(v) = p.edit().putLong("checked", v).apply()

    private companion object {
        const val TUNED_MS = 3 * 3600_000L
    }

    fun bestRoute(network: String): String? = p.getString("best:$network", null)
    /** The best route was measured with a download in the last hours. */
    fun isTuned(network: String) = System.currentTimeMillis() - p.getLong("tuned:$network", 0) in 0 until TUNED_MS
    fun setTuned(network: String, id: String) = p.edit()
        .putString("best:$network", id).putLong("tuned:$network", System.currentTimeMillis()).apply()

    /** After a new code or a new server list, all routes are measured again. */
    fun forgetRoutes() = p.edit().apply {
        p.all.keys.filter { it.startsWith("best:") || it.startsWith("tuned:") }.forEach { remove(it) }
    }.apply()

    fun setBestRoute(network: String, id: String) = p.edit().putString("best:$network", id).apply()
}
