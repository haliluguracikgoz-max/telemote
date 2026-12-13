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

    /// Checks `topic` for `device`, the TV the center is about (nil while no TV is known).
    func run(_ topic: TroubleshootingTopic, for device: TVDevice?) async -> TroubleshootingTestResult {
        switch topic {
        case .vpn:
            return isVPNActive() ? .failed(nil) : .passed
        case .localNetworkPermission:
            return await checkLocalNetworkAccess()
        case .sameNetwork, .tvPower, .tvSettings, .clientIsolation:
            guard let device else { return await findAnyTV() }
            return await reach(device)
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

    /// Any TV the app can control answers a scan.
    private func findAnyTV() async -> TroubleshootingTestResult {
        await scan { updates in
            for await update in updates {
                switch update {
                case .devices(let found) where !found.isEmpty:
                    return .passed
                case .access(.denied), .network(isAvailable: false), .searchFinished:
                    return .failed(nil)
                case .devices, .unsupported, .access, .network:
                    continue
                }
            }
            return nil
        }
    }

    /// iOS lets the app use the local network: a TV answers, or the first search ends without iOS
    /// refusing the browse (iOS has no API to ask; see `LocalNetworkAccess`).
    private func checkLocalNetworkAccess() async -> TroubleshootingTestResult {
        await scan { updates in
            for await update in updates {
                switch update {
                case .access(.granted), .searchFinished:
                    return .passed
                case .devices(let found) where !found.isEmpty:
                    return .passed
                case .access(.denied):
                    return .failed(nil)
                case .devices, .unsupported, .access, .network:
                    continue
                }
            }
            return nil
        }
    }

    /// Feeds a scan to `decide` until it decides, the scan ends, or `scanTimeout` passes; the scan
    /// stops then. Undecided counts as failed.
    private func scan(
        _ decide: @escaping @Sendable (AsyncStream<DiscoveryUpdate>) async -> TroubleshootingTestResult?
    ) async -> TroubleshootingTestResult {
        let discovery = discovery
        let timeout = scanTimeout
        return await withTaskGroup(of: TroubleshootingTestResult?.self) { group in
            group.addTask { await decide(discovery.scan()) }
            group.addTask {
                try? await Task.sleep(for: timeout)
                return nil
            }
            let first = await group.next() ?? nil
            group.cancelAll()
            return first ?? .failed(nil)
        }
    }
}
