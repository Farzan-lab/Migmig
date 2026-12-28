import Foundation
import NetworkExtension

/// Gives the core a file descriptor that carries the phone's packets.
final class TunDevice {
    let fd: Int32
    private var bridge: PacketBridge?

    /// Uses the system's own tunnel device if it can be found, because that needs the least memory.
    /// Otherwise packets are passed on by hand.
    init?(flow: NEPacketTunnelFlow) {
        if let own = TunDevice.systemDevice() {
            fd = own
        } else if let b = PacketBridge(flow: flow) {
            bridge = b
            fd = b.coreSide
        } else {
            return nil
        }
    }

    private static func systemDevice() -> Int32? {
        let systemControl: Int32 = 2 // SYSPROTO_CONTROL
        let interfaceName: Int32 = 2 // UTUN_OPT_IFNAME
        for candidate in Int32(3)..<1024 {
            var name = [CChar](repeating: 0, count: 64)
            var size = socklen_t(name.count - 1)
            if getsockopt(candidate, systemControl, interfaceName, &name, &size) == 0,
               String(cString: name).hasPrefix("utun") {
                return candidate
            }
        }
        return nil
    }
}

/// Copies packets between the system and the core. Each packet has a 4-byte address family in front.
private final class PacketBridge {
    let coreSide: Int32
    private let ourSide: Int32
    private let flow: NEPacketTunnelFlow
    private let source: DispatchSourceRead

    init?(flow: NEPacketTunnelFlow) {
        var pair: [Int32] = [-1, -1]
        guard socketpair(AF_UNIX, SOCK_DGRAM, 0, &pair) == 0 else { return nil }
        for s in pair {
            var size: Int32 = 512 * 1024
            setsockopt(s, SOL_SOCKET, SO_SNDBUF, &size, socklen_t(MemoryLayout<Int32>.size))
            setsockopt(s, SOL_SOCKET, SO_RCVBUF, &size, socklen_t(MemoryLayout<Int32>.size))
            _ = fcntl(s, F_SETFL, O_NONBLOCK)
        }
        self.flow = flow
        ourSide = pair[0]
        coreSide = pair[1]
        source = DispatchSource.makeReadSource(fileDescriptor: pair[0], queue: DispatchQueue(label: "migmig.bridge"))
        source.setEventHandler { [weak self] in self?.fromCore() }
        source.setCancelHandler { pair.forEach { close($0) } }
        source.resume()
        fromSystem()
    }

    deinit { source.cancel() }

    private func fromCore() {
        var buffer = [UInt8](repeating: 0, count: 4 + 65_535)
        for _ in 0..<64 {
            let n = read(ourSide, &buffer, buffer.count)
            guard n > 4 else { return }
            let family = NSNumber(value: Int32(buffer[3]))
            flow.writePackets([Data(buffer[4..<n])], withProtocols: [family])
        }
    }

    private func fromSystem() {
        flow.readPackets { [weak self] packets, protocols in
            guard let self else { return }
            for (packet, family) in zip(packets, protocols) {
                var frame = Data([0, 0, 0, UInt8(truncatingIfNeeded: family.intValue)])
                frame.append(packet)
                // A full buffer drops the packet, like any busy network. TCP sends it again.
                _ = frame.withUnsafeBytes { write(self.ourSide, $0.baseAddress, $0.count) }
            }
            self.fromSystem()
        }
    }
}
