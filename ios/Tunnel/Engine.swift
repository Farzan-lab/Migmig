import Foundation

/// Connects, stays connected and moves to a better route. The same behaviour as the Android service.
actor Engine {
    private var profile: Profile
    private var pinned: String?
    private let tun: TunDevice
    private let store: EngineStore
    /// Called with true when the internet is really reachable, and with false while searching.
    private let onChange: (Bool) -> Void

    private var job: Task<Void, Never>?
    private var proxy: LocalProxy?
    private var active = 0
    private var failures = 0
    private var quality: Quality?
    private var asleep = false
    private var online = true
    private var network = "other"
    private var nextSearch = Date.distantPast
    private(set) var status: TunnelStatus

    init(profile: Profile, pinned: String?, tun: TunDevice, onChange: @escaping (Bool) -> Void) {
        store = EngineStore(base: profile)
        self.profile = store.newest(profile)
        self.pinned = pinned
        self.tun = tun
        self.onChange = onChange
        status = TunnelStatus(phase: .connecting, route: "", ping: 0,
                              routes: self.profile.routes.map { .init(id: $0.id, name: $0.name) })
    }

    func start() { restart() }

    func stop() async {
        job?.cancel()
        await job?.value
        Core.stop()
    }

    func pin(_ id: String?) {
        guard id != pinned else { return }
        pinned = id
        restart()
    }

    func setAsleep(_ value: Bool) { asleep = value }

    func networkChanged(online: Bool, name: String, first: Bool) {
        self.online = online
        network = name
        if !online {
            status.phase = .noNetwork
            onChange(false)
        } else if !first {
            // Wi-Fi <-> mobile data: old connections are dead, so start again right away.
            failures = 0
            restart()
        }
    }

    private func restart() {
        let old = job
        old?.cancel()
        job = Task {
            await old?.value
            await self.run()
        }
    }

    private func pause(_ seconds: Double) async {
        try? await Task.sleep(nanoseconds: UInt64(seconds * 1e9))
    }

    private func run() async {
        while !Task.isCancelled {
            if await connect() {
                await watch()
            } else if !Task.isCancelled {
                failures += 1
                status.phase = online ? .retrying : .noNetwork
                onChange(false)
                // All servers may be blocked. A signed update can still bring new ones.
                if online, failures % 3 == 1, await update(throughTunnel: false) { continue }
                await pause(min(60, 5 * pow(2, Double(min(failures - 1, 4)))))
            }
        }
    }

    // MARK: - Connecting

    private func connect() async -> Bool {
        status.phase = failures == 0 ? .connecting : .retrying
        let fixed = profile.routes.firstIndex { $0.id == pinned }
        let best = profile.routes.firstIndex { $0.id == store.best(network) }
        let order: [Int]
        if let fixed {
            order = [fixed]
        } else if let best {
            order = [best] + profile.routes.indices.filter { $0 != best }
        } else {
            order = Array(profile.routes.indices)
        }

        guard startCore(order[0]), let px = proxy else { return false }
        let known = fixed != nil || best != nil
        let win = await Racer.race(order, stagger: known ? 1.5 : 0.25) {
            try await px.ping(CoreConfig.user($0), timeout: 9)
        }
        guard !Task.isCancelled, let win else { return false }
        if win.route != active, !startCore(win.route) { return false }

        failures = 0
        quality = Quality(firstPing: win.ms)
        if fixed == nil, !store.isTuned(network) { store.setBest(network, profile.routes[win.route].id) }
        show(win.route, win.ms)
        onChange(true)
        return true
    }

    private func show(_ route: Int, _ ms: Int) {
        status = TunnelStatus(phase: .connected, route: profile.routes[route].name, ping: ms,
                              routes: profile.routes.map { .init(id: $0.id, name: $0.name) })
    }

    private func startCore(_ route: Int) -> Bool {
        Core.stop()
        guard let port = LocalProxy.freePort() else { return false }
        let pass = UUID().uuidString
        do {
            try Core.start(CoreConfig.build(profile, active: route, proxyPort: Int(port), proxyPass: pass, tunFd: tun.fd))
        } catch {
            NSLog("MigMig core: %@", error.localizedDescription)
            return false
        }
        proxy = LocalProxy(port: port, pass: pass)
        active = route
        return true
    }

    // MARK: - Staying connected

    /// Returns when the connection is lost, so that `run` connects again.
    private func watch() async {
        if await update(throughTunnel: true) { return }
        await pause(5) // the first pages of the user come first
        await optimize(slow: false)
        var delay = 60.0
        while !Task.isCancelled {
            await pause(delay)
            if Task.isCancelled { return }
            if asleep { continue } // no work while the phone sleeps
            guard let px = proxy else { return }
            let route = active
            // Two attempts, so one lost packet on a weak network does not cause a reconnect.
            let win = await Racer.race([route, route], stagger: 2.5) { try await px.ping(CoreConfig.user($0), timeout: 6) }
            if Task.isCancelled { return }
            guard let win else {
                if asleep { continue }
                onChange(false)
                return
            }
            show(route, win.ms)
            var q = quality ?? Quality(firstPing: win.ms)
            let verdict = q.add(win.ms)
            quality = q
            delay = verdict == .suspect ? 8 : 60
            await optimize(slow: verdict == .slow)
        }
    }

    /// Looks for a faster route next to the running connection, which goes on undisturbed.
    private func optimize(slow: Bool) async {
        guard let px = proxy, profile.routes.count > 1, !profile.routes.contains(where: { $0.id == pinned }) else { return }
        if slow ? Date() < nextSearch : store.isTuned(network) { return }
        nextSearch = Date().addingTimeInterval(300)
        let current = active
        var routes = Array(([current] + profile.routes.indices.filter { $0 != current }).prefix(6))

        if slow {
            var pings: [Int: Int] = [:]
            for i in routes where !Task.isCancelled {
                guard let a = try? await px.ping(CoreConfig.user(i), timeout: 5),
                      let b = try? await px.ping(CoreConfig.user(i), timeout: 5) else { continue }
                pings[i] = min(a, b)
            }
            guard let candidate = Quality.better(pings, than: current, factor: 0.6) else { return }
            routes = [current, candidate]
        }
        guard #available(iOS 17.0, macOS 14.0, *) else {
            // Older iOS cannot measure real speed through one route, so the ping alone decides.
            if slow, routes.count == 2, !Task.isCancelled { move(to: routes[1]) }
            return
        }
        // A low ping can hide a throttled route, so real speed decides.
        var speeds: [Int: Int] = [:]
        for i in routes where !Task.isCancelled {
            if let ms = try? await px.timeDownload(CoreConfig.user(i)) { speeds[i] = ms }
        }
        guard !Task.isCancelled, speeds[current] != nil else { return }
        let pick = Quality.better(speeds, than: current, factor: slow ? 0.95 : 0.75)
        store.setTuned(network, profile.routes[pick ?? current].id)
        // The regular measurement only helps the next connection. Open videos and calls are not cut.
        if slow, let pick { move(to: pick) }
    }

    private func move(to route: Int) {
        guard startCore(route) else { return }
        quality = nil
        show(route, status.ping)
    }

    // MARK: - Server list updates

    /// Returns true if a new server list was installed.
    private func update(throughTunnel: Bool) async -> Bool {
        if throughTunnel, !store.updateIsDue { return false }
        for url in profile.updateURLs where !Task.isCancelled {
            var data: Data?
            if throughTunnel, let px = proxy {
                if #available(iOS 17.0, macOS 14.0, *) {
                    data = try? await px.fetch(CoreConfig.user(active), url)
                } else {
                    data = try? await LocalProxy.fetchDirect(url)
                }
            } else {
                data = try? await LocalProxy.fetchDirect(url)
            }
            guard let data else { continue }
            do {
                let fresh = try profile.openUpdate(String(decoding: data, as: UTF8.self))
                store.updateChecked()
                guard let fresh else { return false } // genuine, but nothing new
                store.save(fresh)
                profile = fresh
                return true
            } catch {
                continue // damaged or forged: try the next address
            }
        }
        return false
    }
}

/// Small notes that the tunnel keeps for itself.
struct EngineStore {
    private let d = UserDefaults.standard
    private let base: String

    init(base: Profile) {
        self.base = base.json
        // A new invite code: forget what was learned with the old one.
        if d.string(forKey: "base") != base.json {
            d.dictionaryRepresentation().keys
                .filter { $0.hasPrefix("best:") || $0.hasPrefix("tuned:") || $0 == "fresh" || $0 == "checked" }
                .forEach { d.removeObject(forKey: $0) }
            d.set(base.json, forKey: "base")
        }
    }

    func newest(_ p: Profile) -> Profile {
        guard let text = d.string(forKey: "fresh"), let fresh = try? Profile(json: text), fresh.rev > p.rev else { return p }
        return fresh
    }

    func save(_ p: Profile) { d.set(p.json, forKey: "fresh") }

    var updateIsDue: Bool { Date().timeIntervalSince1970 - d.double(forKey: "checked") > 12 * 3600 }
    func updateChecked() { d.set(Date().timeIntervalSince1970, forKey: "checked") }

    func best(_ network: String) -> String? { d.string(forKey: "best:" + network) }
    func setBest(_ network: String, _ id: String) { d.set(id, forKey: "best:" + network) }
    func isTuned(_ network: String) -> Bool { Date().timeIntervalSince1970 - d.double(forKey: "tuned:" + network) < 3 * 3600 }
    func setTuned(_ network: String, _ id: String) {
        setBest(network, id)
        d.set(Date().timeIntervalSince1970, forKey: "tuned:" + network)
    }
}
