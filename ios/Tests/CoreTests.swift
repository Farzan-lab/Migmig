import XCTest

/// Runs on the build machine. ios/test.sh supplies a real invite code and update from server/migmig.py.
final class CoreTests: XCTestCase {
    private func env(_ name: String) throws -> String {
        try XCTUnwrap(ProcessInfo.processInfo.environment[name], "run ios/test.sh")
    }

    func testInviteAndConfig() throws {
        let code = try env("MIGMIG_CODE")
        let p = try Profile(invite: "سلام، کد شما:\n\(code)\nممنون")
        XCTAssertGreaterThanOrEqual(p.routes.count, 2)
        XCTAssertThrowsError(try Profile(invite: String(code.prefix(code.count / 2))))
        // The app's real config, used by test.sh with a real Xray.
        let config = try CoreConfig.build(p, active: 0, proxyPort: 18080, proxyPass: "test", tunFd: nil)
        try config.write(toFile: try env("MIGMIG_OUT"), atomically: true, encoding: .utf8)
    }

    func testSignedUpdate() throws {
        let p = try Profile(invite: try env("MIGMIG_CODE"))
        let text = try String(contentsOfFile: try env("MIGMIG_UPDATE"), encoding: .utf8)
        let fresh = try XCTUnwrap(try p.openUpdate(text))
        XCTAssertGreaterThan(fresh.rev, p.rev)
        XCTAssertNil(try fresh.openUpdate(text))
        let forged = text.replacingOccurrences(of: "\"iv\": \"", with: "\"iv\": \"00").replacingOccurrences(of: "00\",", with: "\",")
        XCTAssertThrowsError(try p.openUpdate(forged == text ? "{}" : forged))
    }

    func testRace() async {
        func wait(_ s: Double) async throws { try await Task.sleep(nanoseconds: UInt64(s * 1e9)) }
        let start = Date()
        // The first route hangs, the second answers.
        let a = await Racer.race([0, 1], stagger: 0.2) { i, _ in
            try await wait(i == 0 ? 30 : 0.1)
            return 100
        }
        XCTAssertEqual(a?.route, 1)
        XCTAssertLessThan(Date().timeIntervalSince(start), 2)
        // Every route fails.
        let b = await Racer.race([0, 1], stagger: 0.2, limit: 2) { _, _ in throw TimedOut() }
        XCTAssertNil(b)
        // Weak internet: slow, but it does answer.
        let c = await Racer.race([0], stagger: 0.2, again: 1) { _, _ in
            try await wait(3)
            return 3000
        }
        XCTAssertEqual(c?.route, 0)
    }

    func testQuality() {
        var q = Quality(firstPing: 400)
        XCTAssertEqual(q.add(600), .good)
        XCTAssertEqual(q.add(1500), .suspect)
        XCTAssertEqual(q.add(1500), .slow)
        XCTAssertEqual(Quality.better([0: 1000, 1: 700, 2: 400], than: 0, factor: 0.6), 2)
        XCTAssertNil(Quality.better([0: 1000, 1: 700], than: 0, factor: 0.6))
        XCTAssertNil(Quality.better([1: 10], than: 0, factor: 0.6))
    }
}
