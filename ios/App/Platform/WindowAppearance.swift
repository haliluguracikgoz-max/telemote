import UIKit

extension LaunchOptions.Appearance {
    /// Puts every window of the app in this look, sheets and the status bar included. Only UI tests
    /// ask for a look (`--ui-appearance=`); otherwise the app follows the system.
    @MainActor
    func apply() {
        let style: UIUserInterfaceStyle = self == .dark ? .dark : .light
        for case let scene as UIWindowScene in UIApplication.shared.connectedScenes {
            for window in scene.windows {
                window.overrideUserInterfaceStyle = style
            }
        }
    }
}
