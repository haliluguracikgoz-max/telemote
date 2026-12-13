import UIKit

/// The app's own page in the Settings app: the local-network permission and the per-app language
/// live there, so features take `open` as an injected closure.
enum SystemSettings {
    /// Opens Settings > Telemote.
    @MainActor
    static func open() {
        guard let url = URL(string: UIApplication.openSettingsURLString) else { return }
        UIApplication.shared.open(url)
    }
}
