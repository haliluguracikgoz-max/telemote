import Foundation
import PairingFeature

/// The pairing screen's words: brand-aware instructions, one title and body per failure, and the
/// action buttons. Brands appear only through the instructions they need, never by name or logo.
extension TVBrandFamily {
    /// The "accept on the TV" step's title: Samsung's prompt says Allow; LG and others say Accept.
    var acceptTitle: LocalizedStringResource {
        switch self {
        case .samsung: L10n.Pairing.Accept.allowTitle
        case .lg, .roku, .androidTV, .other: L10n.Pairing.Accept.acceptTitle
        }
    }

    /// What the user does on the TV while its prompt is shown.
    var acceptBody: LocalizedStringResource {
        switch self {
        case .samsung: L10n.Pairing.Accept.allowBody
        case .lg: L10n.Pairing.Accept.acceptBody
        case .roku, .androidTV, .other: L10n.Pairing.Accept.genericBody
        }
    }
}

extension PairingFailure {
    /// The failure's title. Samsung reports a Deny made now or earlier as "unauthorized"
    /// (`ms.channel.unauthorized`), so on Samsung both read as a declined request.
    func title(for brand: TVBrandFamily) -> LocalizedStringResource {
        switch reason {
        case .unreachable: L10n.Pairing.Failure.Unreachable.title
        case .connectionRefused: L10n.Pairing.Failure.ConnectionRefused.title
        case .timedOut: L10n.Pairing.Failure.TimedOut.title
        case .pairingRequired: L10n.Pairing.Failure.PairingRequired.title
        case .rejected: L10n.Pairing.Failure.Rejected.title
        case .promptExpired: L10n.Pairing.Failure.PromptExpired.title
        case .wrongCode: L10n.Pairing.Failure.WrongCode.title
        case .unauthorized:
            brand == .samsung ? L10n.Pairing.Failure.Rejected.title : L10n.Pairing.Failure.Unauthorized.title
        case .unsupported: L10n.Pairing.Failure.Unsupported.title
        case .limitedMode: L10n.Pairing.Failure.LimitedMode.title
        case .certificateChanged: L10n.Pairing.Failure.CertificateChanged.title
        case .untrustedHost: L10n.Pairing.Failure.UntrustedHost.title
        case .unexpectedReply: L10n.Pairing.Failure.UnexpectedReply.title
        case .disabledRemotely: L10n.Pairing.Failure.DisabledRemotely.title
        case .unknown: L10n.Pairing.Failure.Unknown.title
        }
    }

    /// The failure's explanation and next step. A Samsung TV remembers a Deny, so its text leads
    /// the user to the TV's device list.
    func message(for brand: TVBrandFamily) -> LocalizedStringResource {
        switch reason {
        case .unreachable: L10n.Pairing.Failure.Unreachable.body
        case .connectionRefused: L10n.Pairing.Failure.ConnectionRefused.body
        case .timedOut: L10n.Pairing.Failure.TimedOut.body
        case .pairingRequired: L10n.Pairing.Failure.PairingRequired.body
        case .rejected:
            brand == .samsung ? L10n.Pairing.Failure.Rejected.bodyDeviceList : L10n.Pairing.Failure.Rejected.body
        case .promptExpired: L10n.Pairing.Failure.PromptExpired.body
        case .wrongCode: L10n.Pairing.Failure.WrongCode.body
        case .unauthorized:
            brand == .samsung ? L10n.Pairing.Failure.Rejected.bodyDeviceList : L10n.Pairing.Failure.Unauthorized.body
        case .unsupported: L10n.Pairing.Failure.Unsupported.body
        case .limitedMode: L10n.Pairing.Failure.LimitedMode.body
        case .certificateChanged: L10n.Pairing.Failure.CertificateChanged.body
        case .untrustedHost: L10n.Pairing.Failure.UntrustedHost.body
        case .unexpectedReply: L10n.Pairing.Failure.UnexpectedReply.body
        case .disabledRemotely: L10n.Pairing.Failure.DisabledRemotely.body
        case .unknown: L10n.Pairing.Failure.Unknown.body
        }
    }
}

extension PairingAction {
    /// The button title. After Roku Limited mode, "Try again" tests the TV setting again.
    func title(retestsOnForeground: Bool) -> LocalizedStringResource {
        switch self {
        case .tryAgain: retestsOnForeground ? L10n.Pairing.Action.testAgain : L10n.Pairing.Action.tryAgain
        case .pairAgain: L10n.Pairing.Action.pairAgain
        case .troubleshoot: L10n.Pairing.Action.getHelp
        case .close: L10n.Pairing.Action.close
        }
    }

    /// A stable name for UI tests.
    var identifier: String {
        switch self {
        case .tryAgain: "tryAgain"
        case .pairAgain: "pairAgain"
        case .troubleshoot: "troubleshoot"
        case .close: "close"
        }
    }
}
