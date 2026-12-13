import Foundation
import Testing

@testable import Transport

@Suite("TLS trust decisions")
struct TrustPolicyTests {
    let leaf = Data("tv certificate".utf8)
    let otherLeaf = Data("another certificate".utf8)

    @Test func preflightRefusesTOFUForNamesAndPublicAddresses() throws {
        try ServerTrust.system.preflight(host: "api.example.com")
        try ServerTrust.trustOnFirstUse(pinnedSHA256: nil).preflight(host: "192.168.1.20")
        try ServerTrust.trustOnFirstUse(pinnedSHA256: nil).preflight(host: "fe80::1%en0")
        for host in ["samsung.local", "8.8.8.8", "localhost", ""] {
            #expect(throws: TransportError.tls(.untrustedHost)) {
                try ServerTrust.trustOnFirstUse(pinnedSHA256: nil).preflight(host: host)
            }
        }
    }

    @Test func systemTrustNeverBypassesValidation() {
        #expect(ServerTrust.system.verdict(host: "192.168.1.20", leafDER: leaf) == .systemValidation)
        #expect(ServerTrust.system.verdict(host: "api.example.com", leafDER: nil) == .systemValidation)
    }

    @Test func firstUseAcceptsAndReportsTheCertificate() {
        let verdict = ServerTrust.trustOnFirstUse(pinnedSHA256: nil).verdict(host: "192.168.1.20", leafDER: leaf)
        #expect(verdict == .accept(PeerCertificate(der: leaf)))
        guard case .accept(let certificate) = verdict else { return }
        #expect(certificate.sha256 == Hashing.sha256(leaf))
    }

    @Test func pinsAreEnforced() {
        let pinned = ServerTrust.trustOnFirstUse(pinnedSHA256: Hashing.sha256(leaf))
        #expect(pinned.verdict(host: "10.0.0.7", leafDER: leaf) == .accept(PeerCertificate(der: leaf)))
        #expect(pinned.verdict(host: "10.0.0.7", leafDER: otherLeaf) == .reject(.tls(.certificateChanged)))
        #expect(pinned.verdict(host: "203.0.113.9", leafDER: leaf) == .reject(.tls(.untrustedHost)))
    }

    @Test func aMissingCertificateFailsTheHandshake() {
        let trust = ServerTrust.trustOnFirstUse(pinnedSHA256: nil)
        #expect(trust.verdict(host: "192.168.1.20", leafDER: nil) == .reject(.tlsHandshakeFailed))
        #expect(trust.verdict(host: "192.168.1.20", leafDER: Data()) == .reject(.tlsHandshakeFailed))
    }
}

@Suite("URL endpoints")
struct URLEndpointTests {
    @Test(arguments: [
        (
            "ws://192.168.1.20:8001/api/v2/channels/samsung.remote.control",
            URLEndpoint(host: "192.168.1.20", port: 8_001, usesTLS: false)
        ),
        ("wss://192.168.1.20/api", URLEndpoint(host: "192.168.1.20", port: 443, usesTLS: true)),
        ("WS://10.0.0.2", URLEndpoint(host: "10.0.0.2", port: 80, usesTLS: false)),
        ("ws://[fe80::1]:3000/", URLEndpoint(host: "fe80::1", port: 3_000, usesTLS: false)),
    ])
    func webSocketURLs(_ text: String, _ expected: URLEndpoint) throws {
        let url = try #require(URL(string: text))
        #expect(try URLEndpoint.webSocket(url) == expected)
    }

    @Test func httpURLs() throws {
        let plain = try URLEndpoint.http(try #require(URL(string: "http://192.168.1.30:8060/query/device-info")))
        #expect(plain == URLEndpoint(host: "192.168.1.30", port: 8_060, usesTLS: false))
        let secure = try URLEndpoint.http(try #require(URL(string: "HTTPS://api.example.com/v1/config")))
        #expect(secure == URLEndpoint(host: "api.example.com", port: 443, usesTLS: true))
    }

    @Test(arguments: ["http://192.168.1.20/", "ftp://192.168.1.20/", "ws://192.168.1.20:0/", "file:///tmp/x"])
    func refusedWebSocketURLs(_ text: String) throws {
        let url = try #require(URL(string: text))
        #expect(throws: TransportError.invalidURL) {
            try URLEndpoint.webSocket(url)
        }
    }

    @Test(arguments: ["ws://192.168.1.20/", "mailto:tv@example.com", "http://192.168.1.20:0/"])
    func refusedHTTPURLs(_ text: String) throws {
        let url = try #require(URL(string: text))
        #expect(throws: TransportError.invalidURL) {
            try URLEndpoint.http(url)
        }
    }
}
