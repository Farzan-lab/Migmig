import Foundation

/// Builds the Xray configuration for one session. The rules are the same as on Android.
enum CoreConfig {
    static let mtu = 1500

    private static let directSites = [
        "domain:ir", "domain:digikala.com", "domain:aparat.com", "domain:filimo.com", "domain:varzesh3.com",
        "domain:cafebazaar.org", "domain:arvancloud.com",
    ]
    private static let privateNets = [
        "10.0.0.0/8", "100.64.0.0/10", "169.254.0.0/16", "172.16.0.0/12", "192.168.0.0/16", "224.0.0.0/4",
    ]

    static func user(_ route: Int) -> String { "r\(route)" }

    static func build(_ p: Profile, active: Int, proxyPort: Int, proxyPass: String, tunFd: Int32?) throws -> String {
        var outbounds: [[String: Any]] = p.routes.enumerated().map { i, r in
            r.outbound.merging(["tag": user(i)]) { _, new in new }
        }
        outbounds.append(["tag": "direct", "protocol": "freedom"])
        outbounds.append(["tag": "block", "protocol": "blackhole"])
        outbounds.append(["tag": "dns-out", "protocol": "dns"])

        // Loopback only, with a new random password every session, so other apps cannot use it.
        let users: [[String: Any]] = p.routes.indices.map { ["user": user($0), "pass": proxyPass] }
        var inbounds: [[String: Any]] = [[
            "tag": "local", "listen": "127.0.0.1", "port": proxyPort, "protocol": "http",
            "settings": ["users": users],
        ]]
        if tunFd != nil {
            inbounds.append([
                "tag": "tun", "port": 0, "protocol": "tun",
                "settings": ["name": "utun99", "mtu": mtu] as [String: Any],
                "sniffing": ["enabled": true, "destOverride": ["http", "tls", "quic"], "routeOnly": true] as [String: Any],
            ])
        }

        var rules: [[String: Any]] = p.routes.indices.map {
            ["inboundTag": ["local"], "user": [user($0)], "outboundTag": user($0)]
        }
        rules.append(["inboundTag": ["dns"], "outboundTag": user(active)])
        rules.append(["port": "53", "outboundTag": "dns-out"])
        rules.append(["ip": ["::/0"], "outboundTag": "block"])
        rules.append(["ip": privateNets, "outboundTag": "direct"])
        rules.append(["domain": directSites + p.direct, "outboundTag": "direct"])
        // QUIC inside a TCP tunnel is slow, so there apps fall back to normal HTTPS.
        if p.routes[active].outbound["protocol"] as? String != "hysteria" {
            rules.append(["network": "udp", "port": "443", "outboundTag": "block"])
        }
        rules.append(["network": "tcp,udp", "outboundTag": user(active)])

        var root: [String: Any] = [
            "log": ["access": "none", "loglevel": "none"],
            "dns": [
                "tag": "dns", "queryStrategy": "UseIPv4", "serveStale": true, "serveExpiredTTL": 86_400,
                "servers": ["https://1.1.1.1/dns-query", "https://8.8.8.8/dns-query"],
            ] as [String: Any],
            // iOS stops a VPN that uses about 50 MB, so buffers are small and idle connections end early.
            "policy": ["levels": ["0": ["handshake": 8, "connIdle": 90, "bufferSize": 32]]],
            "inbounds": inbounds,
            "outbounds": outbounds,
            "routing": ["domainStrategy": "AsIs", "rules": rules] as [String: Any],
        ]
        if let tunFd { root["env"] = ["xray.tun.fd": String(tunFd)] }
        return String(decoding: try JSONSerialization.data(withJSONObject: root), as: UTF8.self)
    }
}
