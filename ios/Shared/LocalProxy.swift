import Foundation
import Network

/// Talks to the core's private loopback port. The user name selects which route carries the request.
struct LocalProxy {
    let port: UInt16
    let pass: String

    struct Failed: Error {}

    private static let pingHost = "www.gstatic.com"
    private static let testBytes = 400_000

    /// A real round trip to the open internet, in milliseconds.
    func ping(_ user: String, timeout: Double) async throws -> Int {
        let start = Date()
        let auth = Data("\(user):\(pass)".utf8).base64EncodedString()
        let host = LocalProxy.pingHost
        let link = Link(port: port)
        try await withTimeout(timeout) {
            try await withTaskCancellationHandler {
                defer { link.close() }
                try await link.open()
                try await link.send("CONNECT \(host):80 HTTP/1.1\r\nHost: \(host):80\r\nProxy-Authorization: Basic \(auth)\r\n\r\n")
                guard try await link.readHead().contains(" 200") else { throw Failed() }
                try await link.send("GET /generate_204 HTTP/1.1\r\nHost: \(host)\r\nConnection: close\r\n\r\n")
                guard try await link.readHead().contains(" 204") else { throw Failed() }
            } onCancel: {
                link.close()
            }
        }
        return Int(Date().timeIntervalSince(start) * 1000)
    }

    /// Small HTTPS download through one route. Needs the proxy support of iOS 17.
    @available(iOS 17.0, macOS 14.0, *)
    func fetch(_ user: String, _ url: URL) async throws -> Data {
        guard let p = NWEndpoint.Port(rawValue: port) else { throw Failed() }
        var proxy = ProxyConfiguration(httpCONNECTProxy: .hostPort(host: "127.0.0.1", port: p))
        proxy.applyCredential(username: user, password: pass)
        let c = LocalProxy.sessionConfiguration(timeout: 20)
        c.proxyConfigurations = [proxy]
        return try await LocalProxy.get(url, c)
    }

    /// Milliseconds for a small download: this counts both delay and real speed.
    @available(iOS 17.0, macOS 14.0, *)
    func timeDownload(_ user: String) async throws -> Int {
        let n = LocalProxy.testBytes
        guard let url = URL(string: "https://speed.cloudflare.com/__down?bytes=\(n)") else { throw Failed() }
        let start = Date()
        guard try await fetch(user, url).count >= n else { throw Failed() }
        return Int(Date().timeIntervalSince(start) * 1000)
    }

    /// Recovery path when every server is blocked: the update file itself may still be reachable.
    static func fetchDirect(_ url: URL) async throws -> Data {
        try await get(url, sessionConfiguration(timeout: 8))
    }

    private static func sessionConfiguration(timeout: Double) -> URLSessionConfiguration {
        let c = URLSessionConfiguration.ephemeral
        c.urlCache = nil
        c.timeoutIntervalForRequest = timeout
        c.timeoutIntervalForResource = timeout * 2
        return c
    }

    private static func get(_ url: URL, _ c: URLSessionConfiguration) async throws -> Data {
        let session = URLSession(configuration: c)
        defer { session.finishTasksAndInvalidate() }
        let (data, response) = try await session.data(from: url)
        guard (response as? HTTPURLResponse)?.statusCode == 200, data.count < 1_000_000 else { throw Failed() }
        return data
    }

    /// A free loopback port for the next session.
    static func freePort() -> UInt16? {
        let s = socket(AF_INET, SOCK_STREAM, 0)
        guard s >= 0 else { return nil }
        defer { close(s) }
        var a = sockaddr_in()
        a.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        a.sin_family = sa_family_t(AF_INET)
        a.sin_addr.s_addr = inet_addr("127.0.0.1")
        var size = socklen_t(MemoryLayout<sockaddr_in>.size)
        let ok = withUnsafeMutablePointer(to: &a) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                bind(s, $0, size) == 0 && getsockname(s, $0, &size) == 0
            }
        }
        return ok ? UInt16(bigEndian: a.sin_port) : nil
    }
}

/// One plain TCP connection with async calls.
private final class Link: @unchecked Sendable {
    private let connection: NWConnection

    init(port: UInt16) {
        connection = NWConnection(host: "127.0.0.1", port: NWEndpoint.Port(rawValue: port) ?? 1, using: .tcp)
    }

    func close() { connection.cancel() }

    func open() async throws {
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
            connection.stateUpdateHandler = { [connection] state in
                switch state {
                case .ready:
                    connection.stateUpdateHandler = nil
                    c.resume()
                case .failed, .waiting, .cancelled:
                    connection.stateUpdateHandler = nil
                    c.resume(throwing: LocalProxy.Failed())
                default:
                    break
                }
            }
            connection.start(queue: DispatchQueue(label: "migmig.link"))
        }
    }

    func send(_ text: String) async throws {
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
            connection.send(content: Data(text.utf8), completion: .contentProcessed { error in
                if let error { c.resume(throwing: error) } else { c.resume() }
            })
        }
    }

    /// Reads up to the empty line and returns the first line.
    func readHead() async throws -> String {
        var head = Data()
        while head.range(of: Data("\r\n\r\n".utf8)) == nil {
            guard head.count < 32_000 else { throw LocalProxy.Failed() }
            head.append(try await receive())
        }
        return String(decoding: head, as: UTF8.self).components(separatedBy: "\r\n")[0]
    }

    private func receive() async throws -> Data {
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<Data, Error>) in
            connection.receive(minimumIncompleteLength: 1, maximumLength: 4096) { data, _, _, error in
                if let data, !data.isEmpty { c.resume(returning: data) } else { c.resume(throwing: error ?? LocalProxy.Failed()) }
            }
        }
    }
}
