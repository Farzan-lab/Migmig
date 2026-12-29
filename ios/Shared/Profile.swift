import CommonCrypto
import CryptoKit
import Foundation

struct Route {
    let id: String
    let name: String
    let outbound: [String: Any]
    /// A very slow lifeline, used only while no other route works.
    var last = false
}

enum ProfileError: Error {
    case noCode, damaged, badSignature
}

/// Everything the app knows about the servers. The same invite codes and updates as on Android.
struct Profile {
    let json: String
    let rev: Int
    let routes: [Route]
    let direct: [String]
    let updateURLs: [URL]
    private let publicKey: Data?
    private let secret: Data?

    init(json: String) throws {
        guard let o = try JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any],
              o["v"] as? Int == 1, let rev = o["rev"] as? Int,
              let list = o["routes"] as? [[String: Any]], !list.isEmpty
        else { throw ProfileError.damaged }
        self.json = json
        self.rev = rev
        routes = try list.map {
            guard let id = $0["id"] as? String, let name = $0["name"] as? String,
                  let out = $0["outbound"] as? [String: Any]
            else { throw ProfileError.damaged }
            return Route(id: id, name: name, outbound: out, last: $0["last"] as? Bool ?? false)
        }
        direct = o["direct"] as? [String] ?? []
        let update = o["update"] as? [String: Any]
        updateURLs = (update?["urls"] as? [String] ?? []).compactMap(URL.init(string:)).filter { $0.scheme == "https" }
        publicKey = (update?["pub"] as? String).flatMap { Data(base64Encoded: $0) }
        secret = (update?["key"] as? String).flatMap(Profile.hex)
    }

    /// Accepts a whole pasted message and finds the code in it.
    init(invite text: String) throws {
        let prefix = "migmig1."
        guard let start = text.range(of: prefix)?.upperBound else { throw ProfileError.noCode }
        let allowed = Set("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_")
        var body = String(text[start...].prefix { allowed.contains($0) })
            .replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while body.count % 4 != 0 { body += "=" }
        guard body.count < 200_000, let packed = Data(base64Encoded: body) else { throw ProfileError.damaged }
        try self.init(json: String(decoding: Profile.gunzip(packed), as: UTF8.self))
    }

    /// Verifies the signature first, decrypts second. Returns nil if this is not newer than what we have.
    func openUpdate(_ text: String) throws -> Profile? {
        guard let publicKey, let secret,
              let box = try JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: String],
              let ivText = box["iv"], let iv = Profile.hex(ivText), iv.count == kCCBlockSizeAES128,
              let dataText = box["data"], let data = Data(base64Encoded: dataText),
              let sig = box["sig"].flatMap({ Data(base64Encoded: $0) })
        else { throw ProfileError.damaged }
        let key = try P256.Signing.PublicKey(derRepresentation: publicKey)
        let signature = try P256.Signing.ECDSASignature(derRepresentation: sig)
        guard key.isValidSignature(signature, for: Data("migmig-update:\(ivText).\(dataText)".utf8)) else {
            throw ProfileError.badSignature
        }
        let plain = try Profile.decrypt(data, key: secret, iv: iv)
        let fresh = try Profile(json: String(decoding: plain, as: UTF8.self))
        return fresh.rev > rev ? fresh : nil
    }

    // MARK: - Helpers

    private static func hex(_ s: String) -> Data? {
        guard s.count % 2 == 0 else { return nil }
        var out = Data()
        var i = s.startIndex
        while i < s.endIndex {
            let j = s.index(i, offsetBy: 2)
            guard let b = UInt8(s[i..<j], radix: 16) else { return nil }
            out.append(b)
            i = j
        }
        return out
    }

    /// Apple's "zlib" is the bare deflate stream, so the gzip header and trailer are removed here.
    private static func gunzip(_ d: Data) throws -> Data {
        let b = [UInt8](d)
        guard b.count > 18, b[0] == 0x1f, b[1] == 0x8b, b[2] == 8, b[3] == 0 else { throw ProfileError.damaged }
        let body = Data(b[10..<(b.count - 8)])
        guard let out = try? (body as NSData).decompressed(using: .zlib) as Data else { throw ProfileError.damaged }
        let t = b[(b.count - 4)...]
        let size = t.reversed().reduce(0) { $0 << 8 | Int($1) }
        guard out.count == size else { throw ProfileError.damaged } // cut off
        return out
    }

    private static func decrypt(_ data: Data, key: Data, iv: Data) throws -> Data {
        var out = [UInt8](repeating: 0, count: data.count + kCCBlockSizeAES128)
        var done = 0
        let status = CCCrypt(CCOperation(kCCDecrypt), CCAlgorithm(kCCAlgorithmAES), CCOptions(kCCOptionPKCS7Padding),
                             [UInt8](key), key.count, [UInt8](iv), [UInt8](data), data.count, &out, out.count, &done)
        guard status == kCCSuccess else { throw ProfileError.damaged }
        return Data(out[0..<done])
    }
}
