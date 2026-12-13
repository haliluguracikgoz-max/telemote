import Foundation
import RemoteCore

/// What the remote's Source key does on a TV (#27), from the keys it accepts and the capabilities
/// it reports.
public enum SourceButton: Hashable, Sendable {
    /// Sends the TV's own Source key (`RemoteKey.input`): the TV opens its source menu, and the
    /// user moves through it with the D-pad (Samsung).
    case key
    /// Shows the TV's inputs to switch to (`Capability.inputList` and `.inputSwitch`).
    /// `hasMenuKey`: the TV also has a Source key, which the list offers for the TV's own menu
    /// (LG, the Demo TV).
    case list(hasMenuKey: Bool)

    /// The Source key of a TV with these keys and capabilities, or nil when the TV can neither
    /// list and switch its inputs nor take a Source key (Roku players, Android TV).
    public init?(keys: Set<RemoteKey>, capabilities: Set<Capability>) {
        if capabilities.isSuperset(of: [.inputList, .inputSwitch]) {
            self = .list(hasMenuKey: keys.contains(.input))
        } else if keys.contains(.input) {
            self = .key
        } else {
            return nil
        }
    }

    /// Pressing the key shows the TV's inputs (`RemoteScreenModel.inputPicker`).
    public var listsInputs: Bool {
        switch self {
        case .key: false
        case .list: true
        }
    }
}

/// The Source list while it shows (#27): the TV's inputs to switch to.
public struct InputPicker: Hashable, Sendable {
    public enum Content: Hashable, Sendable {
        /// Waiting for the TV's inputs.
        case loading
        /// The TV's inputs in its own order; empty when it reported none.
        case inputs([TVInput])
        /// The inputs could not be loaded: why, then Try Again (`RemoteScreenModel.reloadInputs()`).
        case failed(RemoteIssue)
    }

    public internal(set) var content: Content
    /// The TV also has a Source key: the list offers it to open the TV's own source menu.
    public let offersTVMenu: Bool

    /// The inputs worth a row: each id once, and none without an id or a name. TVs name their
    /// inputs, and a nameless row could not be told apart from the others.
    static func listing(_ inputs: [TVInput]) -> [TVInput] {
        var seen: Set<String> = []
        var listed: [TVInput] = []
        for input in inputs {
            let hasName = !input.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            guard !input.id.isEmpty, hasName, seen.insert(input.id).inserted else { continue }
            listed.append(input)
        }
        return listed
    }
}
