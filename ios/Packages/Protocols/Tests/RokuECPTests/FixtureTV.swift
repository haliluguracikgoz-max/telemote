import Foundation
import RemoteCore
import Synchronization
import Transport
import TransportTesting

@testable import RokuECP

/// A fake Roku for controller tests. It answers each request with the response of a fixture HTTP
/// case, chosen by the device's profile, mode and power state like the mock TV, and logs every
/// request as `METHOD target` (for example `POST /keypress/Home`).
final class FixtureTV: Sendable {
    enum Profile: Sendable {
        case tv
        case stick
    }

    enum Mode: Sendable {
        case enabled
        /// Firmware without `ecp-setting-mode` (Roku OS 14.1.4), control allowed.
        case enabledWithoutModeField
        /// "Control by mobile apps" Limited, as observed (only device-info and active-app answer).
        case limited
        /// Firmware without `ecp-setting-mode`, Limited.
        case limitedWithoutModeField
        /// Every request answers 401.
        case disabled
        /// No HTTP answer at all (deep standby, another network).
        case unreachable
    }

    enum Answer: Sendable {
        /// The response of a fixture HTTP case.
        case fixture(String)
        case body(status: Int, body: String)
        case bytes(status: Int, body: Data)
        /// No HTTP answer: the transport fails with this error.
        case failure(TransportError)
    }

    struct Configuration: Sendable {
        var profile: Profile = .tv
        var mode: Mode = .enabled
        var isStandby = false
        /// Answers for exact requests (`POST /launch/99`), before the routing rules.
        var overrides: [String: Answer] = [:]
        var latency: Duration = .zero
    }

    static let host = "192.168.1.134"
    static let origin = "http://192.168.1.134:8060"

    let http: FakeHTTPClient
    private let router: FixtureRouter

    init(_ configuration: Configuration = Configuration()) throws {
        let router = FixtureRouter(manifest: try RokuFixtures.manifest(), configuration: configuration)
        self.router = router
        self.http = FakeHTTPClient { request in
            try await router.answer(request)
        }
    }

    func controller() -> RokuECPController {
        RokuECPController(device: TVDevice(tvProtocol: .rokuECP, name: "Roku", host: Self.host), http: http)
    }

    /// A controller that has connected; the log starts empty.
    func connectedController() async throws -> RokuECPController {
        let controller = self.controller()
        try await controller.connect(pairing: nil)
        clearLog()
        return controller
    }

    /// Requests since the start or the last `clearLog()`, in the order they arrived.
    var log: [String] { router.state.withLock { $0.log } }

    /// The most requests that were answered at the same time since the last `clearLog()`.
    var maximumConcurrentRequests: Int { router.state.withLock { $0.maximumInFlight } }

    func clearLog() {
        router.state.withLock { current in
            current.log.removeAll()
            current.maximumInFlight = current.inFlight
        }
    }

    func setMode(_ mode: Mode) {
        router.state.withLock { current in
            current.configuration.mode = mode
        }
    }

    func setStandby(_ isStandby: Bool) {
        router.state.withLock { current in
            current.configuration.isStandby = isStandby
        }
    }

    func respond(to request: String, with answer: Answer) {
        router.state.withLock { current in
            current.configuration.overrides[request] = answer
        }
    }

    static func describe(_ request: HTTPRequest) -> String {
        let url = request.url.absoluteString
        let target = url.hasPrefix(origin) ? String(url.dropFirst(origin.count)) : url
        return "\(request.method.rawValue) \(target)"
    }

    /// The answer for a request, or nil for no answer at all.
    static func route(_ request: String, _ configuration: Configuration) -> Answer? {
        if let answer = configuration.overrides[request] {
            return answer
        }
        let isCommand = request.hasPrefix("POST ")
        switch configuration.mode {
        case .unreachable:
            return nil
        case .disabled:
            return .fixture(isCommand ? "keypress-disabled" : "device-info-disabled")
        case .limited, .limitedWithoutModeField:
            return .fixture(limitedCase(request) ?? enabledCase(request, configuration))
        case .enabled, .enabledWithoutModeField:
            return .fixture(enabledCase(request, configuration))
        }
    }

    /// The refusal for a request Limited does not allow; nil for one it allows.
    private static func limitedCase(_ request: String) -> String? {
        let refusals = [
            "POST /launch/": "launch-limited-strict",
            "POST /": "keypress-limited",
            "GET /query/apps": "apps-limited",
            "GET /query/media-player": "media-player-limited",
            "GET /query/icon/": "icon-limited",
            "GET /query/tv-channels": "tv-channels-limited",
            "GET /query/tv-active-channel": "tv-active-channel-limited",
            "GET /query/audio-device": "audio-device-limited",
        ]
        let match = refusals.keys.filter { request.hasPrefix($0) }.max { $0.count < $1.count }
        return match.flatMap { refusals[$0] }
    }

    private static func enabledCase(_ request: String, _ configuration: Configuration) -> String {
        if request == "GET /query/device-info" {
            return deviceInfoCase(configuration)
        }
        let isTV = configuration.profile == .tv
        let exact: [String: String] = [
            "GET /query/apps": isTV ? "apps-tv" : "apps-stick",
            "GET /query/active-app": configuration.mode == .limited ? "active-app-limited" : "active-app-home",
            "GET /query/media-player": "media-player-close",
            "GET /query/icon/12": "icon-app",
            "GET /query/tv-channels": isTV ? "tv-channels" : "tv-channels-stick",
            "GET /query/tv-active-channel": "tv-active-channel-tuner",
            "GET /query/audio-device": isTV ? "audio-device" : "audio-device-older-firmware",
            "GET /": "root-description",
        ]
        if let id = exact[request] {
            return id
        }
        let prefixes = [
            ("GET /query/icon/", "icon-unknown-app"),
            ("POST /launch/", "launch-app"),
            ("POST /keypress/", "keypress-home"),
            ("POST /keydown/", "keypress-home"),
            ("POST /keyup/", "keypress-home"),
        ]
        return prefixes.first { request.hasPrefix($0.0) }?.1 ?? "unknown-endpoint"
    }

    private static func deviceInfoCase(_ configuration: Configuration) -> String {
        guard configuration.profile == .tv else {
            return "device-info-stick"
        }
        switch configuration.mode {
        case .limited:
            return "device-info-tv-limited"
        case .enabledWithoutModeField, .limitedWithoutModeField:
            return "device-info-tv-no-ecp-setting-mode"
        default:
            return configuration.isStandby ? "device-info-tv-standby" : "device-info-tv"
        }
    }
}

/// The state behind `FixtureTV`, shared with the fake HTTP client's handler.
private final class FixtureRouter: Sendable {
    struct State {
        var configuration: FixtureTV.Configuration
        var log: [String] = []
        var inFlight = 0
        var maximumInFlight = 0
    }

    let manifest: RokuFixtureManifest
    let state: Mutex<State>

    init(manifest: RokuFixtureManifest, configuration: FixtureTV.Configuration) {
        self.manifest = manifest
        self.state = Mutex(State(configuration: configuration))
    }

    func answer(_ request: HTTPRequest) async throws -> HTTPResponse {
        let line = FixtureTV.describe(request)
        let configuration = state.withLock { current in
            current.log.append(line)
            current.inFlight += 1
            current.maximumInFlight = max(current.maximumInFlight, current.inFlight)
            return current.configuration
        }
        defer {
            state.withLock { current in
                current.inFlight -= 1
            }
        }
        if configuration.latency > .zero {
            try await Task.sleep(for: configuration.latency)
        }
        guard let answer = FixtureTV.route(line, configuration) else {
            throw TransportError.connectionFailed
        }
        switch answer {
        case .fixture(let id):
            guard let response = try manifest.httpCase(id).httpResponse() else {
                throw TransportError.connectionFailed
            }
            return response
        case .body(let status, let body):
            return HTTPResponse(status: status, body: Data(body.utf8))
        case .bytes(let status, let body):
            return HTTPResponse(status: status, body: body)
        case .failure(let error):
            throw error
        }
    }
}
