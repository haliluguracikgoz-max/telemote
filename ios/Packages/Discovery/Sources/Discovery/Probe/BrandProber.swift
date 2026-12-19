import Foundation
import RemoteCore
import Transport

/// Probes the brand endpoints on one host, all brands at once, each within a deadline
/// (spec §5, docs/protocols/*.md):
/// - Samsung: `GET http://<ip>:8001/api/v2/`, or `https://<ip>:8002/api/v2/` when 8001 refuses
///   (samsung.md §2).
/// - Roku: `GET http://<ip>:8060/query/device-info`.
/// - LG: `hello` over `wss://<ip>:3001/` (TOFU, nothing pinned), or `ws://<ip>:3000/` when 3001
///   refuses; then an optional `getSystemInfo` for the model.
/// - Android TV: a TCP connection to the remote port 6466.
struct BrandProber: Sendable {
    struct Report: Sendable {
        var candidates: [DeviceCandidate] = []
        /// The brands whose endpoint answered (even with an error or a refused connection).
        var respondedBrands: Set<ProbeBrand> = []
        /// Those of them that refused every connection: no such TV is there, or it is starting up.
        var refusedBrands: Set<ProbeBrand> = []
        /// What became of the sweep's connections (`look`); empty after a probe.
        var connections: Set<ConnectionResult> = []

        /// True when anything answered: the host exists.
        var hostResponded: Bool {
            !respondedBrands.isEmpty || connections.contains(.open) || connections.contains(.refused)
        }

        mutating func add(_ outcome: BrandOutcome, of brand: ProbeBrand) {
            if let candidate = outcome.candidate {
                candidates.append(candidate)
            }
            if outcome.responded {
                respondedBrands.insert(brand)
            }
            if outcome.isRefusal {
                refusedBrands.insert(brand)
            }
        }

        mutating func merge(_ other: Report) {
            candidates += other.candidates
            respondedBrands.formUnion(other.respondedBrands)
            refusedBrands.formUnion(other.refusedBrands)
            connections.formUnion(other.connections)
        }
    }

    let http: any HTTPClient
    let webSockets: any WebSocketConnecting
    let streams: any StreamConnecting
    let ports: ProbePorts

    init(dependencies: DiscoveryService.Dependencies, ports: ProbePorts = .standard) {
        http = dependencies.http
        webSockets = dependencies.webSockets
        streams = dependencies.streams
        self.ports = ports
    }

    func probe(host: String, brands: Set<ProbeBrand>, timeout: Duration) async -> Report {
        await withTaskGroup(of: (ProbeBrand, BrandOutcome).self) { group in
            for brand in brands {
                group.addTask {
                    let outcome = await self.probe(brand, host: host, timeout: timeout)
                    return (brand, outcome)
                }
            }
            var report = Report()
            for await (brand, outcome) in group {
                report.add(outcome, of: brand)
            }
            return report
        }
    }

    /// The sweep's look for `brand` at a host that may not exist: one connection to the brand's first
    /// port, for `connectTimeout`. A port that opens gets the brand's probe, with `timeout`. A port
    /// that refuses shows that the host exists, so the brand's second port is worth trying too.
    func look(
        for brand: ProbeBrand,
        at host: String,
        connectTimeout: Duration,
        timeout: Duration
    ) async -> Report {
        let connection = await connect(to: host, port: ports.first(of: brand), timeout: connectTimeout)
        var report = Report()
        report.connections = [connection]
        switch connection {
        case .open where brand == .androidTV:
            report.add(Self.androidTVOutcome(.open, host: host), of: brand)  // its probe asks for no more
        case .open:
            report.add(await probe(brand, host: host, timeout: timeout), of: brand)
        case .refused:
            report.add(await probeSecondPort(of: brand, host: host, timeout: timeout), of: brand)
        case .silent, .failed:
            break
        }
        return report
    }

    /// The UPnP description at an SSDP LOCATION.
    func description(at location: URL, timeout: Duration) async -> DeviceDescription? {
        let result = await fetch(location, timeout: timeout, limit: DeviceDescription.maximumBytes)
        guard case .response(let response) = result, response.status == 200 else { return nil }
        return DeviceDescription(xml: response.body)
    }

    private func probe(_ brand: ProbeBrand, host: String, timeout: Duration) async -> BrandOutcome {
        switch brand {
        case .samsung:
            return await probeSamsung(host: host, timeout: timeout)
        case .roku:
            return await probeRoku(host: host, timeout: timeout)
        case .lg:
            return await probeLG(host: host, timeout: timeout)
        case .androidTV:
            return await probeAndroidTV(host: host, timeout: timeout)
        }
    }

    /// What is left to try once `brand`'s first port refused the connection, which shows that the
    /// host exists: Samsung's TLS port, where the same info answers (samsung.md §2, §3), and LG's
    /// plain WebSocket.
    private func probeSecondPort(of brand: ProbeBrand, host: String, timeout: Duration) async -> BrandOutcome {
        switch brand {
        case .samsung:
            return await probeSecureSamsung(host: host, timeout: timeout)
        case .lg:
            return await probePlainLG(host: host, timeout: timeout)
        case .roku, .androidTV:
            return .refusal
        }
    }

    // MARK: - Samsung

    private func probeSamsung(host: String, timeout: Duration) async -> BrandOutcome {
        let plainURL = URLBuilder.url(scheme: "http", host: host, port: ports.samsungHTTP, path: "/api/v2/")
        switch await fetch(plainURL, timeout: timeout) {
        case .response(let response):
            return samsungOutcome(response, host: host)
        case .refused:
            return await probeSecondPort(of: .samsung, host: host, timeout: timeout)
        case .failed:
            return BrandOutcome(candidate: nil, responded: false)
        }
    }

    private func probeSecureSamsung(host: String, timeout: Duration) async -> BrandOutcome {
        let secureURL = URLBuilder.url(scheme: "https", host: host, port: ports.samsungHTTPS, path: "/api/v2/")
        let trust = ServerTrust.trustOnFirstUse(pinnedSHA256: nil)
        guard case .response(let response) = await fetch(secureURL, timeout: timeout, trust: trust) else {
            return .refusal
        }
        return samsungOutcome(response, host: host)
    }

    private func samsungOutcome(_ response: HTTPResponse, host: String) -> BrandOutcome {
        guard response.status == 200, let info = SamsungDeviceInfo(json: response.body) else {
            return BrandOutcome(candidate: nil, responded: true)
        }
        return BrandOutcome(candidate: CandidateFactory.samsung(info, host: host), responded: true)
    }

    // MARK: - Roku

    private func probeRoku(host: String, timeout: Duration) async -> BrandOutcome {
        let url = URLBuilder.url(scheme: "http", host: host, port: ports.roku, path: "/query/device-info")
        switch await fetch(url, timeout: timeout) {
        case .response(let response):
            return BrandOutcome(candidate: Self.rokuCandidate(response, host: host), responded: true)
        case .refused:
            return .refusal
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
            url: URLBuilder.url(scheme: "wss", host: host, port: ports.lgSecure, path: "/"),
            trust: .trustOnFirstUse(pinnedSHA256: nil),
            host: host,
            timeout: timeout
        )
        let first = await secure.run(using: webSockets)
        guard case .refused = first else { return first.outcome }
        return await probeSecondPort(of: .lg, host: host, timeout: timeout)
    }

    private func probePlainLG(host: String, timeout: Duration) async -> BrandOutcome {
        let plain = LGProbe(
            url: URLBuilder.url(scheme: "ws", host: host, port: ports.lgPlain, path: "/"),
            trust: .system,
            host: host,
            timeout: timeout
        )
        return await plain.run(using: webSockets).outcome
    }

    // MARK: - Android TV

    private func probeAndroidTV(host: String, timeout: Duration) async -> BrandOutcome {
        let result = await connect(to: host, port: ports.androidTV, timeout: timeout)
        return Self.androidTVOutcome(result, host: host)
    }

    private static func androidTVOutcome(_ result: ConnectionResult, host: String) -> BrandOutcome {
        switch result {
        case .open:
            let candidate = CandidateFactory.androidTV(host: host, name: nil, bluetoothMAC: nil, source: .unicastProbe)
            return BrandOutcome(candidate: candidate, responded: true)
        case .refused:
            return .refusal
        case .silent, .failed:
            return BrandOutcome(candidate: nil, responded: false)
        }
    }

    // MARK: - TCP

    /// Opens a TCP connection and closes it again.
    private func connect(to host: String, port: Int, timeout: Duration) async -> ConnectionResult {
        let streams = self.streams
        let request = StreamRequest(host: host, port: UInt16(clamping: port), connectTimeout: timeout)
        let result: ConnectionResult? = await withDeadline(timeout + .milliseconds(200)) {
            do {
                let connection = try await streams.connect(request)
                await connection.close()
                return .open
            } catch let error as TransportError where error == .connectionRefused {
                return .refused
            } catch let error as TransportError where error == .timedOut {
                return .silent
            } catch {
                return .failed
            }
        }
        return result ?? .silent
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

/// The brand ports probes use: always the standard ones in the app; tests point them at mock TVs.
struct ProbePorts: Hashable, Sendable {
    var samsungHTTP = 8001
    var samsungHTTPS = 8002
    var lgSecure = 3001
    var lgPlain = 3000
    var roku = 8060
    var androidTV = 6466

    static let standard = ProbePorts()

    /// The port that `brand`'s probe tries first.
    func first(of brand: ProbeBrand) -> Int {
        switch brand {
        case .samsung:
            return samsungHTTP
        case .lg:
            return lgSecure
        case .roku:
            return roku
        case .androidTV:
            return androidTV
        }
    }
}

/// What one brand probe learned.
struct BrandOutcome: Sendable {
    /// The first port refused the connection, and the second one, where the brand has one, gave no
    /// answer either.
    static let refusal = BrandOutcome(candidate: nil, responded: true, isRefusal: true)

    var candidate: DeviceCandidate?
    var responded: Bool
    var isRefusal = false
}

private enum FetchResult: Sendable {
    case response(HTTPResponse)
    case refused
    case failed
}

/// What became of one TCP connection.
enum ConnectionResult: Hashable, Sendable {
    case open
    case refused
    /// It got out, but nobody answered in time.
    case silent
    /// It failed before that: iOS blocks the app, or rejects the address for now because nobody
    /// answered there several times.
    case failed
}
