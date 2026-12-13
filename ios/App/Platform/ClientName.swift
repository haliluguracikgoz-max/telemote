import UIKit

/// The name this remote shows on a TV while pairing and in the TV's list of connected devices,
/// such as "Telemote (iPhone)". Protocols send it as plain data, so it is not localized, and it
/// stays printable ASCII because some TVs garble anything else. It never contains the user's
/// device name.
enum ClientName {
    /// Longer names are cut: some TVs truncate or reject them.
    static let maximumLength = 40

    /// "<app> (<model>)", reduced to printable ASCII and `maximumLength` characters.
    static func make(appName: String, deviceModel: String) -> String {
        let app = printableASCII(appName)
        let model = printableASCII(deviceModel)
        let name: String
        switch (app.isEmpty, model.isEmpty) {
        case (false, false):
            name = "\(app) (\(model))"
        case (false, true):
            name = app
        case (true, _):
            name = model
        }
        return String(name.prefix(maximumLength))
    }

    /// The name for this device ("iPhone", "iPad").
    @MainActor
    static func current(appName: String) -> String {
        make(appName: appName, deviceModel: UIDevice.current.model)
    }

    private static func printableASCII(_ text: String) -> String {
        let scalars = text.unicodeScalars.filter { (0x20...0x7E).contains($0.value) }
        var result = String(String.UnicodeScalarView(scalars))
        while result.contains("  ") {
            result = result.replacingOccurrences(of: "  ", with: " ")
        }
        return result.trimmingCharacters(in: .whitespaces)
    }
}
