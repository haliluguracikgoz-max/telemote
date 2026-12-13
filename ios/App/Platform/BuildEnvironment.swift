import BackendClient
import StoreKit

/// Where this build comes from, for the `environment` of usage events and diagnostics: an Xcode
/// (DEBUG) build, TestFlight or the App Store.
enum BuildEnvironment {
    /// nil when StoreKit cannot tell; usage events then leave it out.
    static func current() async -> TelemetryClient.Environment? {
        #if DEBUG
        return .development
        #else
        guard let result = try? await AppTransaction.shared else { return nil }
        switch result {
        case .verified(let transaction), .unverified(let transaction, _):
            return environment(of: transaction.environment)
        }
        #endif
    }

    /// TestFlight builds run in the sandbox.
    static func environment(of store: AppStore.Environment) -> TelemetryClient.Environment? {
        switch store {
        case .production: .production
        case .sandbox: .beta
        case .xcode: .development
        default: nil
        }
    }
}
