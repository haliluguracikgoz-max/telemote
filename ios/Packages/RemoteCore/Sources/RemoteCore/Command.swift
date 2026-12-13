import Foundation

/// One thing to tell a TV. Remote buttons, macros, widgets, App Intents and the AI assistant all
/// produce `Command`s; adapters execute them with `TVController.perform(_:)`.
public enum Command: Hashable, Sendable {
    case key(RemoteKey, KeyAction)
    /// Inserts text into the TV's focused field.
    case text(String)
    /// Deletes characters before the cursor.
    case deleteBackward(count: Int)
    /// Submits the TV's focused field (Enter / Done).
    case submitText
    /// Sets the volume level, 0...100.
    case setVolume(Int)
    case setMute(Bool)
    /// Launches an app, optionally with a deep link or content id the app understands.
    case launchApp(id: String, deepLink: String?)
    case switchInput(id: String)
    case openChannel(id: String)
    case powerOn
    case powerOff
    case screenOff
    /// Moves the pointer by a relative amount in points (LG pointer socket).
    case pointerMove(dx: Double, dy: Double)
    case pointerClick
    case pointerScroll(dx: Double, dy: Double)

    /// Limits enforced when decoding, so a damaged macro or sync record cannot flood a TV.
    public enum Limits {
        public static let maximumTextLength = 1_000
        public static let maximumDeleteCount = 1_000
        public static let maximumIdentifierLength = 2_048
        public static let maximumPointerDelta = 10_000.0
    }
}

extension Command: Codable {
    private enum CodingKeys: String, CodingKey {
        case type, key, action, text, count, level, muted, id, deepLink, dx, dy
    }

    private enum Kind: String, Codable {
        case key, text, deleteBackward, submitText, setVolume, setMute, launchApp, switchInput, openChannel
        case powerOn, powerOff, screenOff, pointerMove, pointerClick, pointerScroll
    }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        func identifier(_ key: CodingKeys) throws -> String {
            let value = try container.decode(String.self, forKey: key)
            guard !value.isEmpty, value.count <= Limits.maximumIdentifierLength else {
                throw DecodingError.dataCorruptedError(forKey: key, in: container, debugDescription: "Bad identifier")
            }
            return value
        }
        func delta(_ key: CodingKeys) throws -> Double {
            let value = try container.decode(Double.self, forKey: key)
            guard value.isFinite, abs(value) <= Limits.maximumPointerDelta else {
                throw DecodingError.dataCorruptedError(forKey: key, in: container, debugDescription: "Bad delta")
            }
            return value
        }
        switch try container.decode(Kind.self, forKey: .type) {
        case .key:
            let key = try container.decode(RemoteKey.self, forKey: .key)
            self = .key(key, try container.decodeIfPresent(KeyAction.self, forKey: .action) ?? .tap)
        case .text:
            let text = try container.decode(String.self, forKey: .text)
            guard text.count <= Limits.maximumTextLength else {
                throw DecodingError.dataCorruptedError(forKey: .text, in: container, debugDescription: "Text too long")
            }
            self = .text(text)
        case .deleteBackward:
            let count = try container.decode(Int.self, forKey: .count)
            guard (1...Limits.maximumDeleteCount).contains(count) else {
                throw DecodingError.dataCorruptedError(forKey: .count, in: container, debugDescription: "Bad count")
            }
            self = .deleteBackward(count: count)
        case .submitText:
            self = .submitText
        case .setVolume:
            let level = try container.decode(Int.self, forKey: .level)
            guard (0...100).contains(level) else {
                throw DecodingError.dataCorruptedError(forKey: .level, in: container, debugDescription: "Bad level")
            }
            self = .setVolume(level)
        case .setMute:
            self = .setMute(try container.decode(Bool.self, forKey: .muted))
        case .launchApp:
            let deepLink = try container.decodeIfPresent(String.self, forKey: .deepLink)
            if let deepLink, deepLink.count > Limits.maximumIdentifierLength {
                throw DecodingError.dataCorruptedError(forKey: .deepLink, in: container, debugDescription: "Bad link")
            }
            self = .launchApp(id: try identifier(.id), deepLink: deepLink)
        case .switchInput:
            self = .switchInput(id: try identifier(.id))
        case .openChannel:
            self = .openChannel(id: try identifier(.id))
        case .powerOn:
            self = .powerOn
        case .powerOff:
            self = .powerOff
        case .screenOff:
            self = .screenOff
        case .pointerMove:
            self = .pointerMove(dx: try delta(.dx), dy: try delta(.dy))
        case .pointerClick:
            self = .pointerClick
        case .pointerScroll:
            self = .pointerScroll(dx: try delta(.dx), dy: try delta(.dy))
        }
    }

    public func encode(to encoder: any Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        switch self {
        case .key(let key, let action):
            try container.encode(Kind.key, forKey: .type)
            try container.encode(key, forKey: .key)
            try container.encode(action, forKey: .action)
        case .text(let text):
            try container.encode(Kind.text, forKey: .type)
            try container.encode(text, forKey: .text)
        case .deleteBackward(let count):
            try container.encode(Kind.deleteBackward, forKey: .type)
            try container.encode(count, forKey: .count)
        case .submitText:
            try container.encode(Kind.submitText, forKey: .type)
        case .setVolume(let level):
            try container.encode(Kind.setVolume, forKey: .type)
            try container.encode(level, forKey: .level)
        case .setMute(let muted):
            try container.encode(Kind.setMute, forKey: .type)
            try container.encode(muted, forKey: .muted)
        case .launchApp(let id, let deepLink):
            try container.encode(Kind.launchApp, forKey: .type)
            try container.encode(id, forKey: .id)
            try container.encodeIfPresent(deepLink, forKey: .deepLink)
        case .switchInput(let id):
            try container.encode(Kind.switchInput, forKey: .type)
            try container.encode(id, forKey: .id)
        case .openChannel(let id):
            try container.encode(Kind.openChannel, forKey: .type)
            try container.encode(id, forKey: .id)
        case .powerOn:
            try container.encode(Kind.powerOn, forKey: .type)
        case .powerOff:
            try container.encode(Kind.powerOff, forKey: .type)
        case .screenOff:
            try container.encode(Kind.screenOff, forKey: .type)
        case .pointerMove(let dx, let dy):
            try container.encode(Kind.pointerMove, forKey: .type)
            try container.encode(dx, forKey: .dx)
            try container.encode(dy, forKey: .dy)
        case .pointerClick:
            try container.encode(Kind.pointerClick, forKey: .type)
        case .pointerScroll(let dx, let dy):
            try container.encode(Kind.pointerScroll, forKey: .type)
            try container.encode(dx, forKey: .dx)
            try container.encode(dy, forKey: .dy)
        }
    }
}

/// A macro (scene): commands run in order with optional pauses, such as "Movie night": power on,
/// HDMI 2, volume 15, launch an app.
public struct CommandPlan: Hashable, Sendable {
    public struct Step: Hashable, Codable, Sendable {
        public var command: Command
        /// Pause after this step, in milliseconds.
        public var delayAfterMilliseconds: Int

        public init(_ command: Command, delayAfterMilliseconds: Int = 0) {
            self.command = command
            self.delayAfterMilliseconds = delayAfterMilliseconds
        }
    }

    public static let maximumSteps = 50
    public static let maximumDelayMilliseconds = 60_000

    public var steps: [Step]

    public init(steps: [Step]) {
        self.steps = steps
    }
}

extension CommandPlan: Codable {
    private enum CodingKeys: String, CodingKey {
        case steps
    }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let steps = try container.decode([Step].self, forKey: .steps)
        guard steps.count <= Self.maximumSteps,
            steps.allSatisfy({ (0...Self.maximumDelayMilliseconds).contains($0.delayAfterMilliseconds) })
        else {
            throw DecodingError.dataCorruptedError(forKey: .steps, in: container, debugDescription: "Bad plan")
        }
        self.steps = steps
    }

    public func encode(to encoder: any Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(steps, forKey: .steps)
    }
}
