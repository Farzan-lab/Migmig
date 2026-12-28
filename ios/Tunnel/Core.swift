import Foundation
import LibXray

/// The Xray core (libXray). Every call is one JSON request and one JSON answer.
enum Core {
    struct Failure: LocalizedError {
        let errorDescription: String?
    }

    static func start(_ config: String) throws { try call("runXray", ["xrayJson": config]) }
    static func stop() { try? call("stopXray", [:]) }

    private static func call(_ method: String, _ payload: [String: Any]) throws {
        let request: [String: Any] = ["apiVersion": 3, "method": method, "payload": payload]
        let text = String(decoding: try JSONSerialization.data(withJSONObject: request), as: UTF8.self)
        guard let argument = strdup(text) else { throw Failure(errorDescription: "memory") }
        defer { free(argument) }
        guard let answer = CGoInvoke(argument) else { throw Failure(errorDescription: "no answer") }
        defer { CGoFree(answer) }
        let o = try JSONSerialization.jsonObject(with: Data(String(cString: answer).utf8)) as? [String: Any]
        guard o?["success"] as? Bool == true else {
            throw Failure(errorDescription: o?["error"] as? String ?? "core error")
        }
    }
}
