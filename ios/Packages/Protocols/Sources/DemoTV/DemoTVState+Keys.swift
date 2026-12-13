import Foundation
import RemoteCore

// Remote keys, handled the way a TV does: standby first, then a turned-off picture, then keys
// that work everywhere, then the open menu, then the screen.
extension DemoTVState {
    /// Columns of the home screen grid.
    public static let homeColumns = 4

    mutating func press(_ key: RemoteKey, at date: Date) {
        guard isOn else {
            if key == .power || key == .powerOn {
                turnOn()
            }
            return
        }
        if isPictureOff, !Self.keepsPictureOff(key) {
            // The key only brings the picture back.
            isPictureOff = false
            return
        }
        if pressAnywhere(key, at: date) || pressWhileTypingDigits(key) {
            return
        }
        if menu != nil, pressInMenu(key) {
            return
        }
        switch screen {
        case .home:
            pressOnHome(key, at: date)
        case .input(let input):
            pressOnInput(input, key)
        case .app(let app):
            pressInApp(app, key, at: date)
        }
    }

    /// Sound and power keys work without bringing the picture back.
    private static func keepsPictureOff(_ key: RemoteKey) -> Bool {
        [.volumeUp, .volumeDown, .mute, .power, .powerOff].contains(key)
    }

    /// Keys that act the same on every screen. Returns false for the others.
    private mutating func pressAnywhere(_ key: RemoteKey, at date: Date) -> Bool {
        if let digit = key.digitValue {
            enterDigit(digit)
            return true
        }
        switch key {
        case .power, .powerOff: turnOff()
        case .powerOn: break
        case .volumeUp: changeVolume(by: 1)
        case .volumeDown: changeVolume(by: -1)
        case .mute: setMute(!isMuted)
        case .channelUp: changeChannel(by: 1)
        case .channelDown: changeChannel(by: -1)
        case .previousChannel: goToPreviousChannel()
        case .home: goHome()
        case .menu: menu = menu == nil ? DemoMenu() : nil
        case .input: cycleInput()
        case .search: open(.search, at: date)
        case .exit: exitToLiveTV()
        default: return false
        }
        return true
    }

    /// While digits are typed, OK tunes them at once and Back forgets them.
    private mutating func pressWhileTypingDigits(_ key: RemoteKey) -> Bool {
        guard !enteredDigits.isEmpty else { return false }
        switch key {
        case .select: commitDigits()
        case .back: enteredDigits = ""
        default: return false
        }
        return true
    }

    /// Exit closes the menu, or leaves the home screen and apps for live TV.
    private mutating func exitToLiveTV() {
        if menu != nil {
            menu = nil
        } else if input != .tv {
            switchInput(to: .tv)
        }
    }

    /// Returns false when the key closed the menu and should act on the screen too.
    private mutating func pressInMenu(_ key: RemoteKey) -> Bool {
        guard var current = menu else { return false }
        switch key {
        case .up:
            current.moveFocus(by: -1)
        case .down:
            current.moveFocus(by: 1)
        case .left, .right:
            if current.focus == .pictureMode {
                pictureMode = pictureMode.cycled(by: key == .right ? 1 : -1)
            }
        case .select:
            activate(current.focus)
            return true
        case .back:
            menu = nil
            return true
        default:
            menu = nil
            return false
        }
        menu = current
        return true
    }

    private mutating func activate(_ item: DemoMenu.Item) {
        switch item {
        case .pictureMode:
            pictureMode = pictureMode.cycled(by: 1)
        case .input:
            cycleInput()
        case .pictureOff:
            menu = nil
            isPictureOff = true
        }
    }

    private mutating func pressOnHome(_ key: RemoteKey, at date: Date) {
        switch key {
        case .left: moveHomeFocus(rows: 0, columns: -1)
        case .right: moveHomeFocus(rows: 0, columns: 1)
        case .up: moveHomeFocus(rows: -1, columns: 0)
        case .down: moveHomeFocus(rows: 1, columns: 0)
        case .select:
            let apps = DemoApp.allCases
            guard apps.indices.contains(homeFocus) else { return }
            open(apps[homeFocus], at: date)
        default:
            break
        }
    }

    /// Moves the focus on the grid, stopping at its edges.
    private mutating func moveHomeFocus(rows rowStep: Int, columns columnStep: Int) {
        let columns = Self.homeColumns
        let count = DemoApp.allCases.count
        let rows = (count + columns - 1) / columns
        let row = min(max(homeFocus / columns + rowStep, 0), rows - 1)
        let column = min(max(homeFocus % columns + columnStep, 0), columns - 1)
        homeFocus = min(row * columns + column, count - 1)
    }

    /// Live TV and the HDMI inputs. Up and down change the channel on live TV.
    private mutating func pressOnInput(_ input: DemoInput, _ key: RemoteKey) {
        let banner: DemoHUD.Kind = input == .tv ? .channel : .input
        switch key {
        case .back:
            goHome()
        case .select, .info:
            showHUD(banner)
        case .up where input == .tv:
            changeChannel(by: 1)
        case .down where input == .tv:
            changeChannel(by: -1)
        default:
            break
        }
    }

    private mutating func pressInApp(_ app: DemoApp, _ key: RemoteKey, at date: Date) {
        if key == .back {
            goHome()
        } else if app.content == .search {
            pressInSearch(key, at: date)
        } else {
            pressInPlayer(key, isSlideshow: app.content == .slideshow, at: date)
        }
    }

    /// Left and right move along the results; OK opens one.
    private mutating func pressInSearch(_ key: RemoteKey, at date: Date) {
        switch key {
        case .left:
            searchFocus = max(searchFocus - 1, 0)
        case .right:
            searchFocus = min(searchFocus + 1, max(searchResults.count - 1, 0))
        case .select:
            submitSearch(at: date)
        default:
            break
        }
    }

    /// Transport keys, OK (play or pause) and left and right; up, down and Info show the controls.
    private mutating func pressInPlayer(_ key: RemoteKey, isSlideshow: Bool, at date: Date) {
        guard var current = playback else { return }
        current.settle(at: date)
        switch key {
        case .select, .playPause: current.togglePause(at: date)
        case .play: current.setRate(1, at: date)
        case .pause: current.setRate(0, at: date)
        case .fastForward: current.fastForward(at: date)
        case .rewind: current.rewind(at: date)
        case .stop: current.stop(at: date)
        case .right, .skipForward: current.step(by: 1, isSlideshow: isSlideshow, at: date)
        case .left, .skipBackward: current.step(by: -1, isSlideshow: isSlideshow, at: date)
        case .up, .down, .info: break
        default: return
        }
        playback = current
        showHUD(.playback)
    }
}

extension RemoteKey {
    /// The digit of a number pad key.
    var digitValue: Int? {
        (0...9).first { RemoteKey.digit($0) == self }
    }
}
