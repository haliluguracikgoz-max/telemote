#if canImport(SwiftUI)
import SwiftUI

extension View {
    /// Keeps a control with a physical or temporal direction left-to-right in every language,
    /// including right-to-left Arabic: D-pad arrows, touchpad gestures, media transport, seek and
    /// progress bars, the number pad and keyboard arrow keys (spec §10). Everything else mirrors.
    public func physicalDirection() -> some View {
        environment(\.layoutDirection, .leftToRight)
    }
}
#endif
