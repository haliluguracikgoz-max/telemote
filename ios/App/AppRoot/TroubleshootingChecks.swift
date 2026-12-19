import OnboardingFeature
import PairingFeature
import RemoteCore

/// "Test again" in the troubleshooting center (spec §8.3): whether the problem a topic is about
/// looks fixed now. The VPN check reads the phone's interfaces; the local network permission and
/// the network topics scan, or try the TV when one is known.
struct TroubleshootingChecks: Sendable {
    let sessions: SessionManager
    let discovery: any TVDiscovering
    let isVPNActive: @Sendable () -> Bool
    /// How long a scan may take before the check gives up.
    var scanTimeout: Duration = .seconds(10)
    /// How long a scan must run without iOS refusing it for the local network check to pass:
    /// discovery reports a refusal within about 1.5 seconds, while the search itself may go on for
    /// minutes (#28).
    var accessGrace: Duration = .seconds(2)
    /// For the TV being paired: connects its pairing controller without pairing UI, so the TV
    /// settings check sees what only a connection shows (Roku's "Control by mobile apps").
    var connectWithoutPairing: (@Sendable () async throws -> Void)?

    /// Checks `topic` for `device`, the TV the center is about (nil while no TV is known).
    func run(_ topic: TroubleshootingTopic, for device: TVDevice?) async -> TroubleshootingTestResult {
        switch topic {
        case .vpn:
            return isVPNActive() ? .failed(nil) : .passed
        case .localNetworkPermission:
            return await checkLocalNetworkAccess()
        case .sameNetwork, .tvPower, .restartTV, .clientIsolation:
            guard let device else { return await findAnyTV() }
            return await reach(device)
        case .tvSettings:
            guard let device else { return await findAnyTV() }
            return await checkSettings(of: device)
        case .findIPAddress, .pairAgain:
            // Actions, never tested (`isTestable`).
            return .failed(nil)
        }
    }

    /// The TV answers: the remote's TV connects again through the session; another TV (one being
    /// paired) answers at its address.
    private func reach(_ device: TVDevice) async -> TroubleshootingTestResult {
        if sessions.state.device?.id == device.id {
            do throws(TVError) {
                try await sessions.reconnect()
                return .passed
            } catch {
                return .failed(error)
            }
        }
        do {
            switch try await discovery.probe(host: device.host) {
            case .found:
                return .passed
            case .unsupported:
                return .failed(.unsupported)
            case .notFound:
                return .failed(.unreachable)
            }
        } catch {
            return .failed(.unreachable)
        }
    }

    /// The TV's settings let the app in: the TV answers, and a TV being paired accepts a
    /// connection. Asking for pairing passes: the settings allow it, and pairing comes next.
    private func checkSettings(of device: TVDevice) async -> TroubleshootingTestResult {
        let reached = await reach(device)
        guard reached == .passed, let connectWithoutPairing else { return reached }
        do {
            try await connectWithoutPairing()
            return .passed
        } catch TVError.pairingRequired {
            return .passed
        } catch let error as TVError {
            return .failed(error)
        } catch {
            return .failed(.unreachable)
        }
    }

    /// Any TV the app can control answers a scan.
    private func findAnyTV() async -> TroubleshootingTestResult {
        await scan { updates in
            for await update in updates {
                switch update {
                case .devices(let found) where !found.isEmpty:
                    return .passed
                case .access(.denied), .network(isAvailable: false), .searchFinished:
                    return .failed(nil)
                case .devices, .unsupported, .unresponsive, .access, .network:
                    continue
                }
            }
            return nil
        }
    }

    /// iOS lets the app use the local network, decided from the scan's access state alone: granted
    /// (something on the network answered) passes, denied fails, and a scan still undetermined after
    /// `accessGrace` passes, since a refusal shows sooner (iOS has no API to ask; see
    /// `LocalNetworkAccess`). A listed TV decides nothing: Bonjour alone can list one while iOS blocks
    /// the app's own connections. The search's end is not awaited: it may take minutes (#28).
    private func checkLocalNetworkAccess() async -> TroubleshootingTestResult {
        await scan(timeout: accessGrace, undecided: .passed) { updates in
            for await update in updates {
                switch update {
                case .access(.granted):
                    return .passed
                case .access(.denied):
                    return .failed(nil)
                case .devices, .unsupported, .unresponsive, .access, .network, .searchFinished:
                    continue
                }
            }
            return nil
        }
    }

    /// Feeds a scan to `decide` until it decides, the scan ends, or `timeout` (by default
    /// `scanTimeout`) passes; the scan stops then. Undecided counts as `undecided`.
    private func scan(
        timeout: Duration? = nil,
        undecided: TroubleshootingTestResult = .failed(nil),
        _ decide: @escaping @Sendable (AsyncStream<DiscoveryUpdate>) async -> TroubleshootingTestResult?
    ) async -> TroubleshootingTestResult {
        let discovery = discovery
        let timeout = timeout ?? scanTimeout
        return await withTaskGroup(of: TroubleshootingTestResult?.self) { group in
            group.addTask { await decide(discovery.scan()) }
            group.addTask {
                try? await Task.sleep(for: timeout)
                return nil
            }
            // The first child to finish: the decision, or nil (undecided or timed out).
            let first = await group.next()
            group.cancelAll()
            return first.flatMap { $0 } ?? undecided
        }
    }
}
