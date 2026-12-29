import Foundation

/// Tries routes with a head start for the first one. The next route starts after `stagger` seconds, or at
/// once when a route fails. The first route that really reaches the internet wins.
///
/// On weak internet an answer can take a minute. So a running attempt is never given up before `limit`;
/// when it is silent for `again` seconds, a second one starts next to it, in case the first got lost.
enum Racer {
    struct Win {
        let route: Int
        let ms: Int
    }

    private struct Lane {
        let route: Int
        let late: Bool
        var startAt: Double
        var running = 0
        var fails = 0
        var started = false
    }

    private enum Event {
        case tick
        case done(Int, Win?)
    }

    /// `ping` gets the route and the seconds it may take. `onSlow` is called once after 8 seconds of silence.
    /// Routes in `late` start only after 12 seconds.
    static func race(
        _ order: [Int], stagger: Double, limit: Double = 90, again: Double = 9, late: Set<Int> = [],
        onSlow: @escaping () async -> Void = {}, ping: @escaping (Int, Double) async throws -> Int
    ) async -> Win? {
        let begin = Date()
        return await withTaskGroup(of: Event.self) { group -> Win? in
            var lanes = order.enumerated().map { Lane(route: $1, late: late.contains($1), startAt: late.contains($1) ? 12 : Double($0) * stagger) }
            var slowTold = false
            var ticking = false
            defer { group.cancelAll() }

            while !Task.isCancelled {
                let t = Date().timeIntervalSince(begin)
                if t >= limit { return nil }
                if !slowTold, t >= 8 {
                    slowTold = true
                    await onSlow()
                }
                for i in lanes.indices where lanes[i].startAt <= t && lanes[i].running < 2 {
                    lanes[i].running += 1
                    lanes[i].started = true
                    lanes[i].startAt = t + again
                    let route = lanes[i].route
                    group.addTask {
                        guard let ms = try? await ping(route, limit - t) else { return .done(i, nil) }
                        return .done(i, Win(route: route, ms: ms))
                    }
                }
                // One short timer is enough: it also notices the start times that change on the way.
                if !ticking {
                    ticking = true
                    group.addTask {
                        try? await Task.sleep(nanoseconds: 200_000_000)
                        return .tick
                    }
                }
                guard let event = await group.next() else { return nil }
                switch event {
                case .tick:
                    ticking = false
                case .done(let i, let win):
                    if let win { return win }
                    lanes[i].running -= 1
                    // Refused: try again soon, but with growing pauses. Another route may start right away.
                    if lanes[i].running == 0 {
                        lanes[i].startAt = Date().timeIntervalSince(begin) + pow(2, Double(min(lanes[i].fails, 3)))
                        lanes[i].fails += 1
                    }
                    if let next = lanes.firstIndex(where: { !$0.started && !$0.late }) { lanes[next].startAt = 0 }
                }
            }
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
