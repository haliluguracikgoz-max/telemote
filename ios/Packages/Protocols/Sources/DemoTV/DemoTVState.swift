import Foundation
import RemoteCore

/// What the Demo TV shows.
public enum DemoScreen: Hashable, Sendable {
    /// The home screen with the app grid.
    case home
    /// An input: `.tv` is live TV, an HDMI port shows "no signal".
    case input(DemoInput)
    /// An open app (Live TV opens as `.input(.tv)` instead).
    case app(DemoApp)
}

/// The program playing in a video, music or photo app. The position moves with time while it
/// plays: read it with `position(at:)` on a timeline.
public struct DemoPlayback: Hashable, Sendable {
    /// Seconds per photo in the slideshow.
    public static let slideLength = 5.0
    /// Seconds a skip or a left/right press moves in a video or a song.
    public static let skipLength = 10.0

    /// Length in seconds.
    public let duration: Double
    /// Position in seconds at `anchor`.
    public private(set) var position: Double
    /// 0 paused, 1 playing, 2, 4 or 8 fast-forward, -2, -4 or -8 rewind.
    public private(set) var rate: Double
    /// When `position` was measured.
    public private(set) var anchor: Date

    init(_ program: DemoProgram, at date: Date) {
        duration = program.duration
        position = program.start
        rate = 1
        anchor = date
    }

    public var isPaused: Bool { rate == 0 }

    /// The position at `date`, between 0 and `duration`.
    public func position(at date: Date) -> Double {
        let elapsed = max(0, date.timeIntervalSince(anchor))
        return min(max(position + rate * elapsed, 0), duration)
    }

    /// The photo shown at `date`, from 0 (slideshows only).
    public func slide(at date: Date) -> Int {
        Int(position(at: date) / Self.slideLength)
    }

    /// Fixes the position at `date` before a change. Playback stops at the end, and rewinding
    /// past the start plays from the start.
    mutating func settle(at date: Date) {
        position = position(at: date)
        anchor = date
        if rate > 0, position >= duration {
            rate = 0
        } else if rate < 0, position <= 0 {
            rate = 1
        }
    }

    mutating func setRate(_ newRate: Double, at date: Date) {
        settle(at: date)
        rate = newRate
        restartIfFinished()
    }

    mutating func togglePause(at date: Date) {
        settle(at: date)
        rate = rate == 1 ? 0 : 1
        restartIfFinished()
    }

    /// Playing a program that reached its end starts it over.
    private mutating func restartIfFinished() {
        if rate > 0, position >= duration {
            position = 0
        }
    }

    /// 2x, then 4x, then 8x.
    mutating func fastForward(at date: Date) {
        settle(at: date)
        rate = rate >= 2 ? min(rate * 2, 8) : 2
    }

    /// -2x, then -4x, then -8x.
    mutating func rewind(at date: Date) {
        settle(at: date)
        rate = rate <= -2 ? max(rate * 2, -8) : -2
    }

    mutating func skip(by seconds: Double, at date: Date) {
        settle(at: date)
        position = min(max(position + seconds, 0), duration)
    }

    /// Left and right, and the skip keys: ten seconds in a video or a song, one photo in a
    /// slideshow.
    mutating func step(by direction: Int, isSlideshow: Bool, at date: Date) {
        if isSlideshow {
            moveSlide(by: direction, at: date)
        } else {
            skip(by: Double(direction) * Self.skipLength, at: date)
        }
    }

    /// Moves to the next or previous photo.
    mutating func moveSlide(by step: Int, at date: Date) {
        settle(at: date)
        let count = Int(duration / Self.slideLength)
        let target = min(max(Int(position / Self.slideLength) + step, 0), max(count - 1, 0))
        position = Double(target) * Self.slideLength
    }

    mutating func stop(at date: Date) {
        settle(at: date)
        position = 0
        rate = 0
    }
}

/// The quick settings panel the Menu key opens.
public struct DemoMenu: Hashable, Sendable {
    public enum Item: CaseIterable, Hashable, Sendable {
        case pictureMode
        case input
        /// Turns the picture off; the sound stays and any key brings the picture back.
        case pictureOff
    }

    public internal(set) var focus: Item = .pictureMode

    mutating func moveFocus(by step: Int) {
        let items = Item.allCases
        guard let index = items.firstIndex(of: focus) else { return }
        focus = items[min(max(index + step, 0), items.count - 1)]
    }
}

/// The picture modes in the quick settings. Each one tints the virtual picture.
public enum DemoPictureMode: String, CaseIterable, Hashable, Sendable {
    case standard
    case vivid
    case cinema

    func cycled(by step: Int) -> DemoPictureMode {
        let modes = Self.allCases
        let index = modes.firstIndex(of: self) ?? 0
        return modes[((index + step) % modes.count + modes.count) % modes.count]
    }
}

/// An on-screen display the TV shows for a moment.
public struct DemoHUD: Hashable, Sendable {
    public enum Kind: Hashable, Sendable {
        case volume
        case channel
        case input
        case playback
    }

    public let kind: Kind
    /// Grows with every display, so showing the same kind again restarts its timer.
    public let sequence: Int
}

/// Everything the Demo TV shows, as a value: `DemoTVController` changes it, the app draws it.
public struct DemoTVState: Hashable, Sendable {
    /// The loudest volume (the quietest is 0).
    public static let maximumVolume = 100
    /// The search field keeps at most this many characters.
    public static let maximumSearchLength = 60
    /// Typed channel numbers have at most this many digits.
    static let maximumDigits = 3

    public internal(set) var isOn = true
    /// The picture is off but the sound plays (`Command.screenOff`): any key turns it back on.
    public internal(set) var isPictureOff = false
    public internal(set) var screen = DemoScreen.home
    public internal(set) var volume = 18
    public internal(set) var isMuted = false
    /// The live TV channel, an index into `DemoChannel.lineup`.
    public internal(set) var channelIndex = 0
    public internal(set) var previousChannelIndex: Int?
    /// Digits typed for a channel number, waiting to be tuned.
    public internal(set) var enteredDigits = ""
    /// The focused tile on the home screen, an index into `DemoApp.allCases`.
    public internal(set) var homeFocus = 0
    /// The program in a video, music or photo app.
    public internal(set) var playback: DemoPlayback?
    public internal(set) var searchText = ""
    /// The focused search result, an index into `searchResults`.
    public internal(set) var searchFocus = 0
    public internal(set) var menu: DemoMenu?
    public internal(set) var pictureMode = DemoPictureMode.standard
    public internal(set) var hud: DemoHUD?
    /// Grows with every command the TV receives, even an ignored one: the standby light
    /// flickers, as on a real TV.
    public internal(set) var receivedCommands = 0
    /// The last command the TV received, for UI tests: `key.volumeUp`, `launchApp.movies`, `text`.
    public internal(set) var lastCommand: String?
    public internal(set) var names: DemoTVNames
    private var hudCount = 0

    public init(names: DemoTVNames) {
        self.names = names
    }

    // MARK: - Derived

    /// The live TV channel.
    public var channel: DemoChannel {
        let lineup = DemoChannel.lineup
        return lineup[min(max(channelIndex, 0), lineup.count - 1)]
    }

    /// The input on screen, or nil on the home screen and in apps.
    public var input: DemoInput? {
        if case .input(let input) = screen {
            return input
        }
        return nil
    }

    /// The open app, counting live TV as the Live TV app.
    public var openApp: DemoApp? {
        switch screen {
        case .home: nil
        case .input(let input): input == .tv ? .liveTV : nil
        case .app(let app): app
        }
    }

    /// The search field has the focus (the phone's keyboard types into it).
    public var isTextFieldFocused: Bool {
        isOn && screen == .app(.search)
    }

    /// Apps whose name contains the search text, ignoring case and accents; every app while the
    /// field is empty.
    public var searchResults: [DemoApp] {
        let candidates = DemoApp.allCases.filter { $0 != .search }
        let query = Self.folded(searchText.trimmingCharacters(in: .whitespaces))
        guard !query.isEmpty else { return candidates }
        return candidates.filter { Self.folded(names.name(of: $0)).contains(query) }
    }

    /// The app identifier a real TV would report: nil on the home screen and while off.
    public var foregroundAppID: String? {
        guard isOn else { return nil }
        switch screen {
        case .home: return nil
        case .input(let input): return input == .tv ? DemoApp.liveTV.rawValue : input.rawValue
        case .app(let app): return app.rawValue
        }
    }

    /// The input on screen as `inputs()` lists it (`TVInput.id`), for the remote's Source list (#27):
    /// nil on the home screen, in apps and while off. Opening Live TV shows the TV input.
    public var currentInputID: String? {
        guard isOn else { return nil }
        return input?.rawValue
    }

    /// The snapshot the remote sees.
    func controllerState(isConnected: Bool) -> ControllerState {
        guard isConnected else { return ControllerState(connection: .disconnected) }
        return ControllerState(
            connection: .connected,
            capabilities: DemoTVController.capabilities,
            supportedKeys: DemoTVController.supportedKeys,
            volume: VolumeState(level: volume, isMuted: isMuted),
            foregroundAppID: foregroundAppID,
            currentInputID: currentInputID,
            isTextInputFocused: isTextFieldFocused
        )
    }

    mutating func showHUD(_ kind: DemoHUD.Kind) {
        hudCount += 1
        hud = DemoHUD(kind: kind, sequence: hudCount)
    }

    /// Hides the display, unless a newer one replaced it.
    mutating func hideHUD(sequence: Int) {
        if hud?.sequence == sequence {
            hud = nil
        }
    }

    private static func folded(_ text: String) -> String {
        text.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
    }
}
