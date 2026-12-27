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

    var lastUpdateCheck: Long
        get() = p.getLong("checked", 0)
        set(v) = p.edit().putLong("checked", v).apply()

    fun bestRoute(network: String): String? = p.getString("best:$network", null)
    fun setBestRoute(network: String, id: String) = p.edit().putString("best:$network", id).apply()
}
