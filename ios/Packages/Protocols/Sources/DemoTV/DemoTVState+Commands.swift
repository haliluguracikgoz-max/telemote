import Foundation
import RemoteCore

// Commands other than keys, and the changes keys and commands share.
extension DemoTVState {
    /// Applies one command, as a TV would. A TV in standby ignores everything but power.
    /// Throws `TVError.unsupported` for the pointer, and for an app, input or channel the Demo TV
    /// does not have.
    mutating func perform(_ command: Command, at date: Date) throws(TVError) {
        receivedCommands += 1
        lastCommand = command.demoName
        switch command {
        case .key(let key, let action):
            // Keys arrive as taps: the Demo TV has no native press-and-hold.
            guard action != .up else { return }
            press(key, at: date)
        case .text(let text):
            insertText(text)
        case .deleteBackward(let count):
            deleteBackward(count)
        case .submitText:
            submitSearch(at: date)
        case .setVolume(let level):
            setVolume(level)
        case .setMute(let muted):
            setMute(muted)
        case .launchApp(let id, _):
            try open(appID: id, at: date)
        case .switchInput(let id):
            try switchInput(id: id)
        case .openChannel(let id):
            try tune(channelID: id)
        case .powerOn:
            turnOn()
        case .powerOff:
            turnOff()
        case .screenOff:
            turnPictureOff()
        case .pointerMove, .pointerClick, .pointerScroll:
            throw .unsupported
        }
    }

    private mutating func open(appID: String, at date: Date) throws(TVError) {
        guard let app = DemoApp(rawValue: appID) else { throw .unsupported }
        guard isOn else { return }
        open(app, at: date)
    }

    private mutating func switchInput(id: String) throws(TVError) {
        guard let input = DemoInput(rawValue: id) else { throw .unsupported }
        guard isOn else { return }
        switchInput(to: input)
    }

    private mutating func tune(channelID: String) throws(TVError) {
        guard let index = DemoChannel.lineup.firstIndex(where: { $0.id == channelID }) else { throw .unsupported }
        guard isOn else { return }
        tune(index)
    }

    /// The picture goes dark, the sound stays.
    private mutating func turnPictureOff() {
        guard isOn else { return }
        menu = nil
        isPictureOff = true
    }

    // MARK: - Power

    mutating func turnOn() {
        isOn = true
    }

    /// Standby closes apps, menus and displays; an input stays selected for the next power on.
    mutating func turnOff() {
        isOn = false
        isPictureOff = false
        menu = nil
        hud = nil
        enteredDigits = ""
        playback = nil
        if case .app = screen {
            screen = .home
        }
    }

    // MARK: - Sound

    mutating func changeVolume(by step: Int) {
        setVolume(volume + step)
    }

    /// Any volume change unmutes, as on most TVs.
    mutating func setVolume(_ level: Int) {
        guard isOn else { return }
        volume = min(max(level, 0), Self.maximumVolume)
        isMuted = false
        showHUD(.volume)
    }

    mutating func setMute(_ muted: Bool) {
        guard isOn else { return }
        isMuted = muted
        showHUD(.volume)
    }

    // MARK: - Screens

    mutating func goHome() {
        closeOverlays()
        playback = nil
        screen = .home
    }

    /// Opens an app; the home screen focus follows it.
    mutating func open(_ app: DemoApp, at date: Date) {
        if let index = DemoApp.allCases.firstIndex(of: app) {
            homeFocus = index
        }
        guard app != .liveTV else {
            switchInput(to: .tv)
            return
        }
        closeOverlays()
        screen = .app(app)
        searchText = ""
        searchFocus = 0
        playback = app.program.map { DemoPlayback($0, at: date) }
    }

    /// Switches to an input and shows its name (live TV shows the channel).
    mutating func switchInput(to input: DemoInput) {
        closeOverlays()
        playback = nil
        screen = .input(input)
        showHUD(input == .tv ? .channel : .input)
    }

    /// The Input key: the tuner first, then each HDMI port in turn.
    mutating func cycleInput() {
        switchInput(to: input?.next ?? .tv)
    }

    /// Closes the menu and forgets typed digits.
    mutating func closeOverlays() {
        menu = nil
        enteredDigits = ""
    }

    // MARK: - Channels

    /// Tunes a channel on live TV, switching to it from anywhere.
    mutating func tune(_ index: Int) {
        guard DemoChannel.lineup.indices.contains(index) else { return }
        if index != channelIndex {
            previousChannelIndex = channelIndex
            channelIndex = index
        }
        switchInput(to: .tv)
    }

    /// Channel up and down wrap around the lineup.
    mutating func changeChannel(by step: Int) {
        let count = DemoChannel.lineup.count
        tune(((channelIndex + step) % count + count) % count)
    }

    mutating func goToPreviousChannel() {
        guard let previous = previousChannelIndex else {
            switchInput(to: .tv)
            return
        }
        tune(previous)
    }

    /// Adds a typed digit. A number no other channel number starts with is tuned at once;
    /// otherwise it waits for more digits, OK, or the digit timer.
    mutating func enterDigit(_ digit: Int) {
        menu = nil
        enteredDigits.append(String(digit))
        if isDigitEntryComplete {
            commitDigits()
        }
    }

    /// Tunes the typed number, if a channel has it, and clears the digits either way.
    mutating func commitDigits() {
        let typed = enteredDigits
        enteredDigits = ""
        guard let number = Int(typed), let index = DemoChannel.lineup.firstIndex(where: { $0.number == number }) else {
            return
        }
        tune(index)
    }

    private var isDigitEntryComplete: Bool {
        guard enteredDigits.count < Self.maximumDigits else { return true }
        // Leading zeros keep the entry open: "0" may become "05".
        let significant = String(enteredDigits.drop { $0 == "0" })
        guard !significant.isEmpty else { return false }
        return !DemoChannel.lineup.contains { channel in
            let number = String(channel.number)
            return number.count > significant.count && number.hasPrefix(significant)
        }
    }

    // MARK: - Search field

    mutating func insertText(_ text: String) {
        guard isTextFieldFocused else { return }
        let typed = text.filter { !$0.isNewline }
        searchText = String((searchText + typed).prefix(Self.maximumSearchLength))
        searchFocus = 0
    }

    mutating func deleteBackward(_ count: Int) {
        guard isTextFieldFocused, count > 0 else { return }
        searchText = String(searchText.dropLast(count))
        searchFocus = 0
    }

    /// Enter opens the focused result.
    mutating func submitSearch(at date: Date) {
        guard isTextFieldFocused else { return }
        let results = searchResults
        guard results.indices.contains(searchFocus) else { return }
        open(results[searchFocus], at: date)
    }
}

extension Command {
    /// A short, stable name for UI tests (`DemoTVState.lastCommand`). Typed text stays out of it.
    var demoName: String {
        switch self {
        case .key(let key, _): "key.\(key.rawValue)"
        case .text: "text"
        case .deleteBackward: "deleteBackward"
        case .submitText: "submitText"
        case .setVolume(let level): "setVolume.\(level)"
        case .setMute(let muted): "setMute.\(muted)"
        case .launchApp(let id, _): "launchApp.\(id)"
        case .switchInput(let id): "switchInput.\(id)"
        case .openChannel(let id): "openChannel.\(id)"
        case .powerOn: "powerOn"
        case .powerOff: "powerOff"
        case .screenOff: "screenOff"
        case .pointerMove: "pointerMove"
        case .pointerClick: "pointerClick"
        case .pointerScroll: "pointerScroll"
        }
    }
}
