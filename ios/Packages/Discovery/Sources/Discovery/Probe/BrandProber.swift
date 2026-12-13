import Foundation
import RemoteCore
import Transport

/// Probes the brand endpoints on one host, all brands at once, each within a deadline
/// (spec §5, docs/protocols/*.md):
/// - Samsung: `GET http://<ip>:8001/api/v2/` (thorough probes retry `https://<ip>:8002` when 8001
///   refuses).
/// - Roku: `GET http://<ip>:8060/query/device-info`.
/// - LG: `hello` over `wss://<ip>:3001/` (TOFU, nothing pinned), or `ws://<ip>:3000/` when 3001
///   refuses; then an optional `getSystemInfo` for the model.
/// - Android TV: a TCP connection to the remote port 6466.
struct BrandProber: Sendable {
    struct Report: Sendable {
        var candidates: [DeviceCandidate] = []
        /// True when anything answered (even with an error or a refused connection): the host exists.
        var hostResponded = false
    }

    let http: any HTTPClient
    let webSockets: any WebSocketConnecting
    let streams: any StreamConnecting

    init(dependencies: DiscoveryService.Dependencies) {
        http = dependencies.http
        webSockets = dependencies.webSockets
        streams = dependencies.streams
    }

    func probe(host: String, brands: Set<ProbeBrand>, timeout: Duration, thorough: Bool) async -> Report {
        await withTaskGroup(of: BrandOutcome.self) { group in
            for brand in brands {
                group.addTask { await self.probe(brand, host: host, timeout: timeout, thorough: thorough) }
            }
            var report = Report()
            for await outcome in group {
                if let candidate = outcome.candidate {
                    report.candidates.append(candidate)
                }
                report.hostResponded = report.hostResponded || outcome.responded
            }
            return report
        }
    }

    /// The UPnP description at an SSDP LOCATION.
    func description(at location: URL, timeout: Duration) async -> DeviceDescription? {
        let result = await fetch(location, timeout: timeout, limit: DeviceDescription.maximumBytes)
        guard case .response(let response) = result, response.status == 200 else { return nil }
        return DeviceDescription(xml: response.body)
    }

    private func probe(_ brand: ProbeBrand, host: String, timeout: Duration, thorough: Bool) async -> BrandOutcome {
        switch brand {
        case .samsung:
            return await probeSamsung(host: host, timeout: timeout, thorough: thorough)
        case .roku:
            return await probeRoku(host: host, timeout: timeout)
        case .lg:
            return await probeLG(host: host, timeout: timeout)
        case .androidTV:
            return await probeAndroidTV(host: host, timeout: timeout)
        }
    }

    // MARK: - Samsung

    private func probeSamsung(host: String, timeout: Duration, thorough: Bool) async -> BrandOutcome {
        let plainURL = URLBuilder.url(scheme: "http", host: host, port: 8001, path: "/api/v2/")
        switch await fetch(plainURL, timeout: timeout) {
        case .response(let response):
            return samsungOutcome(response, host: host)
        case .refused where thorough:
            let secureURL = URLBuilder.url(scheme: "https", host: host, port: 8002, path: "/api/v2/")
            let trust = ServerTrust.trustOnFirstUse(pinnedSHA256: nil)
            guard case .response(let response) = await fetch(secureURL, timeout: timeout, trust: trust) else {
                return BrandOutcome(candidate: nil, responded: true)
            }
            return samsungOutcome(response, host: host)
        case .refused:
            return BrandOutcome(candidate: nil, responded: true)
        case .failed:
            return BrandOutcome(candidate: nil, responded: false)
        }
    }

    private func samsungOutcome(_ response: HTTPResponse, host: String) -> BrandOutcome {
        guard response.status == 200, let info = SamsungDeviceInfo(json: response.body) else {
            return BrandOutcome(candidate: nil, responded: true)
        }
        return BrandOutcome(candidate: CandidateFactory.samsung(info, host: host), responded: true)
    }

    // MARK: - Roku

    private func probeRoku(host: String, timeout: Duration) async -> BrandOutcome {
        let url = URLBuilder.url(scheme: "http", host: host, port: 8060, path: "/query/device-info")
        switch await fetch(url, timeout: timeout) {
        case .response(let response):
            return BrandOutcome(candidate: Self.rokuCandidate(response, host: host), responded: true)
        case .refused:
            return BrandOutcome(candidate: nil, responded: true)
        case .failed:
            return BrandOutcome(candidate: nil, responded: false)
        }
    }

    /// 200 with device-info: a Roku with details. 401 from a Roku server: "Control by mobile apps" is
    /// disabled. 403 from a Roku server: a Roku that refused the request.
    static func rokuCandidate(_ response: HTTPResponse, host: String) -> DeviceCandidate? {
        let isRokuServer = response.headers["server"]?.lowercased().contains("roku") == true
        switch response.status {
        case 200:
            if let info = RokuDeviceInfo(xml: response.body) {
                return CandidateFactory.roku(info, host: host)
            }
            return isRokuServer ? CandidateFactory.roku(host: host, support: nil) : nil
        case 401 where isRokuServer:
            return CandidateFactory.roku(host: host, support: .needsSettingChange(.rokuMobileControl))
        case 403 where isRokuServer:
            return CandidateFactory.roku(host: host, support: nil)
        default:
            return nil
        }
    }

    // MARK: - LG

    private func probeLG(host: String, timeout: Duration) async -> BrandOutcome {
        let secure = LGProbe(
            url: URLBuilder.url(scheme: "wss", host: host, port: 3001, path: "/"),
            trust: .trustOnFirstUse(pinnedSHA256: nil),
            host: host,
            timeout: timeout
        )
        let first = await secure.run(using: webSockets)
        guard case .refused = first else { return first.outcome }
        let plain = LGProbe(
            url: URLBuilder.url(scheme: "ws", host: host, port: 3000, path: "/"),
            trust: .system,
            host: host,
            timeout: timeout
        )
        return await plain.run(using: webSockets).outcome
    }

    // MARK: - Android TV

    private func probeAndroidTV(host: String, timeout: Duration) async -> BrandOutcome {
        let streams = self.streams
        let request = StreamRequest(host: host, port: 6466, connectTimeout: timeout)
        let result: ConnectionResult? = await withDeadline(timeout + .milliseconds(200)) {
            do {
                let connection = try await streams.connect(request)
                await connection.close()
                return .open
            } catch let error as TransportError where error == .connectionRefused {
                return .refused
            } catch {
                return .failed
            }
        }
        switch result {
        case .open:
            let candidate = CandidateFactory.androidTV(host: host, name: nil, bluetoothMAC: nil, source: .unicastProbe)
            return BrandOutcome(candidate: candidate, responded: true)
        case .refused:
            return BrandOutcome(candidate: nil, responded: true)
        case .failed, nil:
            return BrandOutcome(candidate: nil, responded: false)
        }
    }

    // MARK: - HTTP

    private func fetch(
        _ url: URL?,
        timeout: Duration,
        trust: ServerTrust = .system,
        limit: Int = 65_536
    ) async -> FetchResult {
        guard let url else { return .failed }
        let http = self.http
        let request = HTTPRequest(url: url, timeout: timeout, trust: trust, maximumResponseBytes: limit)
        let result: FetchResult? = await withDeadline(timeout + .milliseconds(200)) {
            do {
                let response = try await http.send(request)
                return .response(response)
            } catch let error as TransportError where error == .connectionRefused {
                return .refused
            } catch {
                return .failed
            }
        }
        return result ?? .failed
    }
}

/// What one brand probe learned.
struct BrandOutcome: Sendable {
    var candidate: DeviceCandidate?
    var responded: Bool
}

private enum FetchResult: Sendable {
    case response(HTTPResponse)
    case refused
    case failed
}

private enum ConnectionResult: Sendable {
    case open
    case refused
    case failed
}
