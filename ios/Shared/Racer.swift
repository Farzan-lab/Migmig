import Foundation

/// Tries routes with a head start for the first one. The next route starts after `stagger` seconds, or at
/// once when a route fails. The first route that really reaches the internet wins.
enum Racer {
    struct Win {
        let route: Int
        let ms: Int
    }

    private enum Event {
        case tick
        case done(Win?)
    }

    static func race(_ order: [Int], stagger: Double, ping: @escaping (Int) async throws -> Int) async -> Win? {
        await withTaskGroup(of: Event.self) { group -> Win? in
            var next = 0
            var running = 0

            func startNext() {
                guard next < order.count else { return }
                let route = order[next]
                next += 1
                running += 1
                group.addTask {
                    guard let ms = try? await ping(route) else { return .done(nil) }
                    return .done(Win(route: route, ms: ms))
                }
                if next < order.count {
                    group.addTask {
                        try? await Task.sleep(nanoseconds: UInt64(stagger * 1e9))
                        return .tick
                    }
                }
            }

            startNext()
            while !Task.isCancelled, let event = await group.next() {
                switch event {
                case .tick:
                    startNext()
                case .done(let win):
                    running -= 1
                    if let win {
                        group.cancelAll()
                        return win
                    }
                    startNext()
                    if running == 0 {
                        group.cancelAll()
                        return nil
                    }
                }
            }
            group.cancelAll()
            return nil
        }
    }
}

struct TimedOut: Error {}

/// Runs `work`, but gives up after `seconds`.
func withTimeout<T>(_ seconds: Double, _ work: @escaping () async throws -> T) async throws -> T {
    try await withThrowingTaskGroup(of: T.self) { group in
        group.addTask { try await work() }
        group.addTask {
            try await Task.sleep(nanoseconds: UInt64(seconds * 1e9))
            throw TimedOut()
        }
        defer { group.cancelAll() }
        guard let first = try await group.next() else { throw TimedOut() }
        return first
    }
}

/// Decides when a connection has become slow, compared with its own good times.
struct Quality {
    enum Verdict { case good, suspect, slow }

    private(set) var usual: Double
    private var bad = 0

    init(firstPing: Int) { usual = Double(firstPing) }

    mutating func add(_ ms: Int) -> Verdict {
        let v = Double(ms)
        if v > usual * 2, v - usual > 250 {
            bad += 1
            return bad >= 2 ? .slow : .suspect
        }
        bad = 0
        usual = min(v, usual * 1.02)
        return .good
    }

    /// The fastest other route, if it is clearly faster than the current one.
    static func better(_ times: [Int: Int], than current: Int, factor: Double) -> Int? {
        guard let now = times[current],
              let best = times.filter({ $0.key != current }).min(by: { $0.value < $1.value }),
              Double(best.value) < Double(now) * factor
        else { return nil }
        return best.key
    }
}
