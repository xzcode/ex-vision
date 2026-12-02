import Foundation
#if canImport(Darwin)
import Darwin
#else
import Glibc
#endif

public struct ServerOrigin: Equatable {
    public let scheme: String
    public let host: String
    public let port: Int
    public var origin: String {
        let authority = host.contains(":") ? "[\(host)]" : host
        let defaultPort = (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
        return "\(scheme)://\(authority)\(defaultPort ? "" : ":\(port)")"
    }
    public var url: URL { URL(string: origin + "/#live")! }
    public enum Invalid: Error { case origin, localPermission }
    public init(_ input: String, allowLocalHTTP: Bool) throws {
        guard input.count <= 2048, !input.unicodeScalars.contains(where: { $0.value < 32 || $0.value == 127 }),
              let parts = URLComponents(string: input.trimmingCharacters(in: .whitespaces)),
              parts.path.isEmpty || parts.path == "/", parts.query == nil, parts.fragment == nil else { throw Invalid.origin }
        let values = try Self.components(parts)
        scheme = values.0; host = values.1; port = values.2
        guard scheme == "https" || (allowLocalHTTP && Self.localLiteral(host)) else { throw Invalid.localPermission }
    }
    private static func components(_ parts: URLComponents) throws -> (String, String, Int) {
        guard let scheme = parts.scheme?.lowercased(), ["https", "http"].contains(scheme),
              var host = parts.host?.lowercased(), !host.isEmpty,
              parts.user == nil, parts.password == nil, !host.contains("%"), !host.hasSuffix("."),
              !parts.string.orEmpty.contains("\\") else { throw Invalid.origin }
        host = host.trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        guard host.unicodeScalars.allSatisfy({ CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyz0123456789-:.").contains($0) }) else { throw Invalid.origin }
        if host.contains(":") { host = try Self.canonicalIPv6(host) }
        let port = parts.port ?? (scheme == "https" ? 443 : 80)
        guard (1...65535).contains(port) else { throw Invalid.origin }
        return (scheme, host, port)
    }
    public func matches(_ url: URL) -> Bool {
        guard let parts = URLComponents(url: url, resolvingAgainstBaseURL: false), let values = try? Self.components(parts) else { return false }
        return scheme == values.0 && host == values.1 && port == values.2
    }
    public func matches(scheme: String, host: String, port: Int) -> Bool {
        let effectivePort = port == 0 ? (scheme.lowercased() == "https" ? 443 : 80) : port
        var normalizedHost = host.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        if normalizedHost.contains(":") { guard let canonical = try? Self.canonicalIPv6(normalizedHost) else { return false }; normalizedHost = canonical }
        return self.scheme == scheme.lowercased() && self.host == normalizedHost && self.port == effectivePort
    }
    private static func canonicalIPv6(_ host: String) throws -> String {
        var address = in6_addr()
        guard host.withCString({ inet_pton(AF_INET6, $0, &address) }) == 1 else { throw Invalid.origin }
        let bytes = withUnsafeBytes(of: address) { Array($0) }
        guard !(bytes.prefix(10).allSatisfy { $0 == 0 } && bytes[10] == 255 && bytes[11] == 255) else { throw Invalid.origin }
        let capacity = Int(INET6_ADDRSTRLEN)
        var buffer = [CChar](repeating: 0, count: capacity)
        guard inet_ntop(AF_INET6, &address, &buffer, socklen_t(capacity)) != nil else { throw Invalid.origin }
        return String(cString: buffer)
    }
    private static func localLiteral(_ host: String) -> Bool {
        if host == "localhost" { return true }
        if host.contains(":") {
            guard host.unicodeScalars.allSatisfy({ CharacterSet(charactersIn: "0123456789abcdef:.").contains($0) }) else { return false }
            var address = in6_addr()
            guard host.withCString({ inet_pton(AF_INET6, $0, &address) }) == 1 else { return false }
            let bytes = withUnsafeBytes(of: address) { Array($0) }
            return (bytes[0] & 0xfe) == 0xfc || (bytes.dropLast().allSatisfy { $0 == 0 } && bytes.last == 1)
        }
        let parts = host.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4 else { return false }
        var octets: [Int] = []
        for part in parts {
            guard !part.isEmpty, part.count <= 3, part.allSatisfy({ $0 >= "0" && $0 <= "9" }),
                  !(part.count > 1 && part.first == "0"), let n = Int(part), n <= 255 else { return false }
            octets.append(n)
        }
        return octets[0] == 10 || octets[0] == 127 || (octets[0] == 172 && (16...31).contains(octets[1])) || (octets[0] == 192 && octets[1] == 168)
    }
}
private extension Optional where Wrapped == String { var orEmpty: String { self ?? "" } }
