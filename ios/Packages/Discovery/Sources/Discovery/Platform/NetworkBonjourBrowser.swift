import Foundation

#if canImport(Network)
import Network
#endif

/// The platform's Bonjour browser: `NWBrowser` on Apple platforms, none elsewhere.
func platformBonjourBrowser() -> any BonjourBrowsing {
    #if canImport(Network)
    return NetworkBonjourBrowser()
    #else
    return UnavailableBonjourBrowser()
    #endif
}

#if canImport(Network)
/// Bonjour through `NWBrowser`. Each service type is browsed separately (the app's
/// `NSBonjourServices` must list them all). A browse iOS refuses for lack of local network access
/// reports `.permissionDenied`.
struct NetworkBonjourBrowser: BonjourBrowsing {
    /// `kDNSServiceErr_PolicyDenied`: local network access is off for the app.
    static let policyDeniedCode = -65_570

    func browse(serviceTypes: [String]) -> AsyncStream<BonjourEvent> {
        let (stream, continuation) = AsyncStream.makeStream(
            of: BonjourEvent.self,
            bufferingPolicy: .bufferingNewest(256)
        )
        let queue = DispatchQueue(label: "app.telemote.discovery.bonjour")
        let browsers = BrowserGroup()
        for type in serviceTypes {
            let browser = NWBrowser(for: .bonjourWithTXTRecord(type: type, domain: nil), using: NWParameters())
            browser.stateUpdateHandler = { state in
                switch state {
                case .waiting(let error), .failed(let error):
                    if Self.isPolicyDenied(error) {
                        continuation.yield(.permissionDenied)
                    }
                default:
                    break
                }
            }
            browser.browseResultsChangedHandler = { _, changes in
                for change in changes {
                    switch change {
                    case .added(let result), .changed(_, let result, _):
                        if let service = Self.service(from: result) {
                            continuation.yield(.found(service))
                        }
                    default:
                        break
                    }
                }
            }
            browsers.add(browser)
            browser.start(queue: queue)
        }
        continuation.onTermination = { _ in
            browsers.cancelAll()
        }
        return stream
    }

    func resolve(_ service: BonjourService, timeout: Duration) async -> [String] {
        let endpoint = NWEndpoint.service(
            name: service.name,
            type: service.type,
            domain: service.domain,
            interface: nil
        )
        let parameters = NWParameters.udp
        if let options = parameters.defaultProtocolStack.internetProtocol as? NWProtocolIP.Options {
            options.version = .v4
        }
        let box = ConnectionBox(NWConnection(to: endpoint, using: parameters))
        let address = await withDeadline(timeout) {
            try await box.resolvedAddress()
        }
        box.connection.cancel()
        return address.map { [$0] } ?? []
    }

    static func isPolicyDenied(_ error: NWError) -> Bool {
        guard case .dns(let code) = error else { return false }
        return Int(code) == policyDeniedCode
    }

    static func service(from result: NWBrowser.Result) -> BonjourService? {
        guard case .service(let name, let type, let domain, _) = result.endpoint else { return nil }
        var txt = TXTRecord()
        if case .bonjour(let record) = result.metadata {
            txt = TXTRecord(record.dictionary)
        }
        return BonjourService(name: name, type: type, domain: domain, txt: txt)
    }
}

/// The browsers of one browse, cancelled together.
private final class BrowserGroup: @unchecked Sendable {
    // Safety: `browsers` is only touched under `lock`.
    private let lock = NSLock()
    private var browsers: [NWBrowser] = []

    func add(_ browser: NWBrowser) {
        lock.withLock { browsers.append(browser) }
    }

    func cancelAll() {
        let all = lock.withLock {
            defer { browsers.removeAll() }
            return browsers
        }
        for browser in all {
            browser.cancel()
        }
    }
}

private struct ResolutionFailed: Error {}

/// A UDP "connection" to a Bonjour service: getting ready resolves the service's IPv4 address
/// without sending anything.
private final class ConnectionBox: @unchecked Sendable {
    // Safety: NWConnection is thread-safe; `isFinished` is only touched under `lock`.
    let connection: NWConnection
    private let lock = NSLock()
    private var isFinished = false

    init(_ connection: NWConnection) {
        self.connection = connection
    }

    /// Waits until the connection is ready (or fails or is cancelled), then reads the address.
    func resolvedAddress() async throws -> String {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<String, any Error>) in
            connection.stateUpdateHandler = { [self] state in
                switch state {
                case .ready:
                    finish(continuation, with: remoteIPv4Address())
                case .failed, .cancelled:
                    finish(continuation, with: nil)
                default:
                    break
                }
            }
            connection.start(queue: DispatchQueue(label: "app.telemote.discovery.resolve"))
        }
    }

    private func remoteIPv4Address() -> String? {
        guard let endpoint = connection.currentPath?.remoteEndpoint, case .hostPort(let host, _) = endpoint,
            case .ipv4(let address) = host
        else { return nil }
        return IPv4Host(octets: Array(address.rawValue))?.description
    }

    private func finish(_ continuation: CheckedContinuation<String, any Error>, with address: String?) {
        let isFirst = lock.withLock {
            defer { isFinished = true }
            return !isFinished
        }
        guard isFirst else { return }
        if let address {
            continuation.resume(returning: address)
        } else {
            continuation.resume(throwing: ResolutionFailed())
        }
    }
}
#endif
