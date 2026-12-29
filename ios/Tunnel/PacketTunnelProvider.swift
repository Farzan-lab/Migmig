import Foundation
import Network
import NetworkExtension

/// iOS starts this in its own process when the VPN is switched on.
final class PacketTunnelProvider: NEPacketTunnelProvider {
    private var engine: Engine?
    private var monitor: NWPathMonitor?
    private let notifier = Notifier()

    override func startTunnel(options: [String: NSObject]?, completionHandler: @escaping (Error?) -> Void) {
        let settings = (protocolConfiguration as? NETunnelProviderProtocol)?.providerConfiguration
        guard let json = settings?["profile"] as? String, let profile = try? Profile(json: json) else {
            return completionHandler(NEVPNError(.configurationInvalid))
        }
        let pinned = settings?["pinned"] as? String

        setTunnelNetworkSettings(networkSettings()) { [weak self] error in
            guard let self else { return }
            if let error { return completionHandler(error) }
            guard let tun = TunDevice(flow: self.packetFlow) else {
                return completionHandler(NEVPNError(.connectionFailed))
            }
            // iOS waits for the first answer. Later changes are shown as "reasserting".
            let answer = FirstAnswer(completionHandler)
            let engine = Engine(profile: profile, pinned: pinned, tun: tun) { [weak self] connected, route in
                DispatchQueue.main.async {
                    self?.reasserting = !connected
                    answer.give()
                    self?.notifier.change(connected: connected, route: route)
                }
            }
            self.engine = engine
            Task { await engine.start() }
            self.watchNetwork(engine)
        }
    }

    override func stopTunnel(with reason: NEProviderStopReason, completionHandler: @escaping () -> Void) {
        monitor?.cancel()
        DispatchQueue.main.async { self.notifier.clear() }
        let engine = engine
        self.engine = nil
        Task {
            await engine?.stop()
            completionHandler()
        }
    }

    override func sleep(completionHandler: @escaping () -> Void) {
        let engine = engine
        Task {
            await engine?.setAsleep(true)
            completionHandler()
        }
    }

    override func wake() {
        let engine = engine
        Task { await engine?.setAsleep(false) }
    }

    override func handleAppMessage(_ messageData: Data, completionHandler: ((Data?) -> Void)?) {
        guard let engine, let command = try? JSONDecoder().decode(TunnelCommand.self, from: messageData) else {
            completionHandler?(nil)
            return
        }
        Task {
            if case .pin(let id) = command { await engine.pin(id) }
            completionHandler?(try? JSONEncoder().encode(await engine.status))
        }
    }

    private func networkSettings() -> NEPacketTunnelNetworkSettings {
        let s = NEPacketTunnelNetworkSettings(tunnelRemoteAddress: "127.0.0.1")
        let v4 = NEIPv4Settings(addresses: ["172.19.0.1"], subnetMasks: ["255.255.255.252"])
        v4.includedRoutes = [NEIPv4Route.default()]
        s.ipv4Settings = v4
        // IPv6 is captured too, so it cannot leak around the tunnel.
        let v6 = NEIPv6Settings(addresses: ["fd6d:6967::1"], networkPrefixLengths: [126])
        v6.includedRoutes = [NEIPv6Route.default()]
        s.ipv6Settings = v6
        let dns = NEDNSSettings(servers: ["172.19.0.2"])
        dns.matchDomains = [""]
        s.dnsSettings = dns
        s.mtu = NSNumber(value: CoreConfig.mtu)
        return s
    }

    private func watchNetwork(_ engine: Engine) {
        let m = NWPathMonitor(prohibitedInterfaceTypes: [.other, .loopback]) // not our own tunnel
        var last: String?
        m.pathUpdateHandler = { path in
            let online = path.status == .satisfied
            let name = path.usesInterfaceType(.cellular) ? "cell" : "other"
            let key = online ? "\(name)-\(path.availableInterfaces.first?.name ?? "")" : "none"
            guard key != last else { return }
            let first = last == nil
            last = key
            Task { await engine.networkChanged(online: online, name: name, first: first) }
        }
        m.start(queue: DispatchQueue(label: "migmig.network"))
        monitor = m
    }
}

/// The start of a tunnel must be answered exactly once.
private final class FirstAnswer {
    private var handler: ((Error?) -> Void)?

    init(_ handler: @escaping (Error?) -> Void) { self.handler = handler }

    /// Only called on the main queue.
    func give() {
        handler?(nil)
        handler = nil
    }
}
