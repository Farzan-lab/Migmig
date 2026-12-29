import Foundation
import NetworkExtension
import UserNotifications

/// Controls the tunnel from the app's side.
@MainActor
final class VPN: ObservableObject {
    enum Phase { case off, connecting, connected, retrying, noNetwork }

    @Published private(set) var phase = Phase.off
    @Published private(set) var route = ""
    @Published private(set) var ping = 0
    @Published private(set) var routes: [TunnelStatus.RouteName] = []
    @Published private(set) var hasCode = false
    @Published private(set) var pinned: String?
    @Published private(set) var always = false
    @Published var message: String?

    private var manager: NETunnelProviderManager?
    private var observer: NSObjectProtocol?
    private var polling: Task<Void, Never>?

    init() {
        observer = NotificationCenter.default.addObserver(forName: .NEVPNStatusDidChange, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.refresh() }
        }
    }

    func load() async {
        manager = try? await NETunnelProviderManager.loadAllFromPreferences().first
        readManager()
        refresh()
    }

    private var settings: [String: Any] {
        (manager?.protocolConfiguration as? NETunnelProviderProtocol)?.providerConfiguration ?? [:]
    }

    private func readManager() {
        pinned = settings["pinned"] as? String
        always = manager?.isOnDemandEnabled ?? false
        if let json = settings["profile"] as? String, let p = try? Profile(json: json) {
            hasCode = true
            if routes.isEmpty { routes = p.routes.map { .init(id: $0.id, name: $0.name) } }
        } else {
            hasCode = false
        }
    }

    // MARK: - Actions

    /// Saves an invite code and connects. The first time, iOS asks for permission here.
    func use(code: String) async {
        guard let p = try? Profile(invite: code) else {
            message = "این کد درست نیست. کل پیام را دوباره کپی کنید."
            return
        }
        routes = p.routes.map { .init(id: $0.id, name: $0.name) }
        stopTunnel()
        guard await save(profile: p.json, pinned: nil) else { return }
        await connect()
    }

    func connect() async {
        guard let manager else { return }
        do {
            // Another VPN app may have switched ours off.
            if !manager.isEnabled {
                manager.isEnabled = true
                try await manager.saveToPreferences()
                try await manager.loadFromPreferences()
            }
            // A new code may still be waiting for the old tunnel to end.
            for _ in 0..<30 where manager.connection.status == .disconnecting {
                try await Task.sleep(nanoseconds: 100_000_000)
            }
            phase = .connecting
            try manager.connection.startVPNTunnel()
            // Optional: the VPN works the same without it.
            _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert])
        } catch {
            message = "اتصال شروع نشد: \(error.localizedDescription)"
            refresh()
        }
    }

    func disconnect() async {
        // Otherwise iOS would connect again at once.
        if manager?.isOnDemandEnabled == true { await setAlways(false) }
        stopTunnel()
    }

    private func stopTunnel() { manager?.connection.stopVPNTunnel() }

    func pin(_ id: String?) async {
        guard let json = settings["profile"] as? String, await save(profile: json, pinned: id) else { return }
        if let s = await ask(.pin(id)) { apply(s) }
    }

    /// iOS then connects by itself, also after a restart of the phone.
    func setAlways(_ on: Bool) async {
        guard let manager else { return }
        manager.onDemandRules = [NEOnDemandRuleConnect()]
        manager.isOnDemandEnabled = on
        do {
            try await manager.saveToPreferences()
            try await manager.loadFromPreferences()
        } catch {
            message = error.localizedDescription
        }
        always = manager.isOnDemandEnabled
    }

    private func save(profile: String, pinned: String?) async -> Bool {
        let m = manager ?? NETunnelProviderManager()
        let p = NETunnelProviderProtocol()
        p.providerBundleIdentifier = (Bundle.main.bundleIdentifier ?? "") + ".tunnel"
        p.serverAddress = "MigMig"
        var c: [String: Any] = ["profile": profile]
        c["pinned"] = pinned
        p.providerConfiguration = c
        m.protocolConfiguration = p
        m.localizedDescription = "MigMig"
        m.isEnabled = true
        do {
            try await m.saveToPreferences()
            try await m.loadFromPreferences()
        } catch {
            message = "بدون اجازهٔ VPN نمی‌توان وصل شد."
            return false
        }
        manager = m
        readManager()
        return true
    }

    // MARK: - Status

    private func refresh() {
        switch manager?.connection.status ?? .invalid {
        case .connected, .reasserting:
            startPolling()
        case .connecting:
            stopPolling()
            phase = .connecting
        default:
            stopPolling()
            phase = .off
        }
    }

    private func startPolling() {
        guard polling == nil else { return }
        // Green only when the tunnel itself confirms that the internet is reachable.
        if phase == .off { phase = .connecting }
        polling = Task { [weak self] in
            while !Task.isCancelled {
                guard let self else { return }
                if let s = await self.ask(.status), !Task.isCancelled { self.apply(s) }
                let settled = self.phase == .connected
                try? await Task.sleep(nanoseconds: settled ? 3_000_000_000 : 500_000_000)
            }
        }
    }

    private func stopPolling() {
        polling?.cancel()
        polling = nil
    }

    /// No questions to the tunnel while nobody looks at the screen.
    func setVisible(_ visible: Bool) {
        if visible { refresh() } else { stopPolling() }
    }

    private func apply(_ s: TunnelStatus) {
        route = s.route
        ping = s.ping
        routes = s.routes
        switch s.phase {
        case .connecting: phase = .connecting
        case .connected: phase = .connected
        case .retrying: phase = .retrying
        case .noNetwork: phase = .noNetwork
        }
    }

    private func ask(_ command: TunnelCommand) async -> TunnelStatus? {
        guard let session = manager?.connection as? NETunnelProviderSession,
              session.status == .connected || session.status == .reasserting,
              let data = try? JSONEncoder().encode(command)
        else { return nil }
        let answer: Data? = await withCheckedContinuation { c in
            do {
                try session.sendProviderMessage(data) { c.resume(returning: $0) }
            } catch {
                c.resume(returning: nil)
            }
        }
        return answer.flatMap { try? JSONDecoder().decode(TunnelStatus.self, from: $0) }
    }
}
