import Foundation
import ProtocolSupport
import RemoteCore

/// Android TV Remote v2: Android TV, Google TV and Android-based TVs (Sony, Philips, TCL, Hisense,
/// Sharp and others) on ports 6466 and 6467. Protocol notes: `docs/protocols/androidtv.md`.
///
/// The controller pairs with a six-hex-digit code the TV shows (`PairingPrompt.enterCode(.sixHex)`)
/// and keeps the TV's certificate pin in the credential store. Its client certificate comes from
/// `AdapterDependencies.clientIdentities` under `clientIdentityLabel`, shared by every Android TV.
public enum AndroidTVRemoteAdapter: TVAdapter {
    public static var tvProtocol: TVProtocol { .androidTVRemote }

    /// The `clientIdentities` label of the one client certificate that every paired Android TV knows
    /// this install by. Keep it when one TV is forgotten (the others still use it); delete it on
    /// account deletion or a reset. Never change the value: every TV would have to pair again.
    public static let clientIdentityLabel = "androidtv"

    public static func makeController(for device: TVDevice, dependencies: AdapterDependencies) -> any TVController {
        AndroidTVRemoteController(device: device, dependencies: dependencies)
    }
}
