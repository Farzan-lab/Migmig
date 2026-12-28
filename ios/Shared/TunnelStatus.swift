import Foundation

/// What the tunnel tells the app when it asks.
struct TunnelStatus: Codable {
    enum Phase: String, Codable { case connecting, connected, retrying, noNetwork }

    struct RouteName: Codable, Identifiable {
        let id: String
        let name: String
    }

    var phase: Phase
    var route: String
    var ping: Int
    var routes: [RouteName]
}

/// What the app can ask for.
enum TunnelCommand: Codable {
    case status
    case pin(String?)
}
