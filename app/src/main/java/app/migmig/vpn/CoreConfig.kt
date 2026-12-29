package app.migmig.vpn

import org.json.JSONArray
import org.json.JSONObject

/** Builds the Xray configuration for one session. */
object CoreConfig {
    /** Reached without the tunnel: faster, and it saves server traffic. The profile can add more. */
    private val DIRECT = listOf(
        "domain:ir", "domain:digikala.com", "domain:aparat.com", "domain:filimo.com", "domain:varzesh3.com",
        "domain:cafebazaar.org", "domain:arvancloud.com",
    )
    private val PRIVATE = listOf(
        "10.0.0.0/8", "100.64.0.0/10", "169.254.0.0/16", "172.16.0.0/12", "192.168.0.0/16", "224.0.0.0/4",
    )

    fun user(index: Int) = "r$index"

    fun build(profile: Profile, active: Int, proxyPort: Int, proxyPass: String, tun: Boolean = true): String {
        val outbounds = JSONArray()
        profile.routes.forEachIndexed { i, r ->
            outbounds.put(JSONObject(r.outbound.toString()).put("tag", user(i)))
        }
        outbounds.put(obj("tag" to "direct", "protocol" to "freedom"))
        outbounds.put(obj("tag" to "block", "protocol" to "blackhole"))
        outbounds.put(obj("tag" to "dns-out", "protocol" to "dns"))

        // Loopback only, with a new random password every session, so other apps cannot use it.
        val users = profile.routes.indices.map { obj("user" to user(it), "pass" to proxyPass) }
        val inbounds = arr(
            obj(
                "tag" to "local", "listen" to "127.0.0.1", "port" to proxyPort, "protocol" to "http",
                "settings" to obj("users" to arr(*users.toTypedArray())),
            ),
        )
        if (tun) inbounds.put(
            obj(
                "tag" to "tun", "port" to 0, "protocol" to "tun",
                "settings" to obj("name" to "migmig", "mtu" to MTU),
                "sniffing" to obj("enabled" to true, "destOverride" to arr("http", "tls", "quic"), "routeOnly" to true),
            ),
        )

        val rules = JSONArray()
        profile.routes.indices.forEach {
            rules.put(obj("inboundTag" to arr("local"), "user" to arr(user(it)), "outboundTag" to user(it)))
        }
        rules.put(obj("inboundTag" to arr("dns"), "outboundTag" to user(active)))
        rules.put(obj("port" to "53", "outboundTag" to "dns-out"))
        rules.put(obj("ip" to arr("::/0"), "outboundTag" to "block"))
        rules.put(obj("ip" to arr(*PRIVATE.toTypedArray()), "outboundTag" to "direct"))
        rules.put(obj("domain" to arr(*(DIRECT + profile.direct).toTypedArray()), "outboundTag" to "direct"))
        // QUIC inside a TCP tunnel is slow, so there apps fall back to normal HTTPS. Hysteria carries it well.
        if (profile.routes[active].outbound.optString("protocol") != "hysteria") rules.put(obj("network" to "udp", "port" to "443", "outboundTag" to "block"))
        rules.put(obj("network" to "tcp,udp", "outboundTag" to user(active)))

        return obj(
            "log" to obj("access" to "none", "loglevel" to "none"),
            "dns" to obj(
                "tag" to "dns", "queryStrategy" to "UseIPv4",
                // Known names are answered at once and refreshed in the background.
                "serveStale" to true, "serveExpiredTTL" to 86_400,
                "servers" to arr("https://1.1.1.1/dns-query", "https://8.8.8.8/dns-query"),
            ),
            "policy" to obj("levels" to obj("0" to obj("handshake" to 8, "connIdle" to 180)), "system" to obj("statsOutboundDownlink" to true)),
            "stats" to JSONObject(),
            "inbounds" to inbounds,
            "outbounds" to outbounds,
            "routing" to obj("domainStrategy" to "AsIs", "rules" to rules),
        ).toString()
    }

    const val MTU = 1500

    private fun obj(vararg p: Pair<String, Any>) = JSONObject().apply { p.forEach { put(it.first, it.second) } }
    private fun arr(vararg v: Any) = JSONArray().apply { v.forEach { put(it) } }
}
