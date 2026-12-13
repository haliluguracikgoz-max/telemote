import DemoTV
import DesignSystem
import SwiftUI

/// What the virtual TV's screen shows for its state: the picture, tinted by the picture mode,
/// and the on-screen displays on top. `unit` is a hundredth of the screen's height: everything
/// on the TV scales with it, like a real TV's interface.
struct DemoTVPicture: View {
    let tv: DemoTVState?
    let unit: CGFloat

    var body: some View {
        ZStack {
            Tokens.Color.tvScreenOff.color
            if let tv, tv.isOn, !tv.isPictureOff {
                picture(tv)
                    .saturation(tv.pictureMode.saturation)
                    .contrast(tv.pictureMode.contrast)
                    .overlay { tv.pictureMode.tint }
                    .transition(.opacity)
                displays(tv)
            }
        }
        .animation(.easeInOut(duration: 0.3), value: tv?.isOn)
        .animation(.easeInOut(duration: 0.2), value: tv?.isPictureOff)
        .animation(.easeInOut(duration: 0.2), value: tv?.hud)
        .animation(.easeInOut(duration: 0.2), value: tv?.menu)
        .animation(.easeInOut(duration: 0.25), value: tv?.screen)
    }

    @ViewBuilder
    private func picture(_ tv: DemoTVState) -> some View {
        switch tv.screen {
        case .home:
            DemoTVHome(tv: tv, unit: unit)
        case .input(.tv):
            DemoLiveChannel(channel: tv.channel, unit: unit)
        case .input(let input):
            DemoNoSignal(inputName: tv.names.name(of: input), unit: unit)
        case .app(let app):
            appPicture(app, tv: tv)
        }
    }

    @ViewBuilder
    private func appPicture(_ app: DemoApp, tv: DemoTVState) -> some View {
        let showsControls = tv.hud?.kind == .playback || tv.playback?.isPaused == true
        switch app.content {
        case .liveTV:
            DemoLiveChannel(channel: tv.channel, unit: unit)
        case .video:
            DemoVideoPlayer(app: app, playback: tv.playback, showsControls: showsControls, unit: unit)
        case .music:
            DemoMusicPlayer(app: app, playback: tv.playback, unit: unit)
        case .slideshow:
            DemoSlideshow(playback: tv.playback, showsControls: showsControls, unit: unit)
        case .search:
            DemoSearchScreen(tv: tv, unit: unit)
        }
    }

    @ViewBuilder
    private func displays(_ tv: DemoTVState) -> some View {
        if let hud = tv.hud {
            DemoHUDView(kind: hud.kind, tv: tv, unit: unit)
                .transition(.opacity)
        }
        if let menu = tv.menu {
            DemoMenuPanel(menu: menu, tv: tv, unit: unit)
                .transition(.move(edge: .trailing).combined(with: .opacity))
        }
        if !tv.enteredDigits.isEmpty {
            DemoTypedDigits(digits: tv.enteredDigits, unit: unit)
                .transition(.opacity)
        }
    }
}

extension DemoPictureMode {
    /// Vivid is more saturated, cinema a little less, with a warm tint.
    var saturation: Double {
        switch self {
        case .standard: 1
        case .vivid: 1.35
        case .cinema: 0.85
        }
    }

    var contrast: Double {
        switch self {
        case .standard: 1
        case .vivid: 1.12
        case .cinema: 0.95
        }
    }

    var tint: Color {
        switch self {
        case .standard, .vivid: .clear
        case .cinema: Color.orange.opacity(0.1)
        }
    }
}
