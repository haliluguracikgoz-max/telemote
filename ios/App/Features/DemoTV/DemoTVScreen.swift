import DemoTV
import DesignSystem
import SwiftUI

/// The Demo TV in its bezel: it shows, live, what the virtual TV shows as the remote drives it
/// (home screen, channels, apps, playback, quick settings and on-screen displays). Pass the same
/// controller the session uses (`DemoTVStation.shared.controller(for:)`).
///
/// The picture keeps its physical layout in every language, so the remote's left and right
/// arrows move the focus left and right on the screen. VoiceOver reads it as one element that
/// says what is on screen, then the volume. UI tests find it as `demo.screen`: its label is what
/// is on screen (the open app's name, "Home screen", the channel) and its value is the volume.
/// With `exposesStateToUITests`, it also carries the state as plain values for UI tests
/// (`DemoTVTestState`).
struct DemoTVScreen: View {
    private let controller: DemoTVController
    private let exposesStateToUITests: Bool

    @State private var tv: DemoTVState?
    @State private var isLightDimmed = false

    init(controller: DemoTVController, exposesStateToUITests: Bool = false) {
        self.controller = controller
        self.exposesStateToUITests = exposesStateToUITests
    }

    var body: some View {
        television
            .overlay(alignment: .topLeading) {
                if exposesStateToUITests, let tv {
                    DemoTVTestState(tv: tv)
                }
            }
    }

    private var television: some View {
        GeometryReader { proxy in
            let bezel = max(4, proxy.size.width * 0.022)
            ZStack(alignment: .bottom) {
                RoundedRectangle(cornerRadius: bezel * 1.6, style: .continuous)
                    .fill(Tokens.Color.tvBezel.color)
                DemoTVPicture(tv: tv, unit: max(1, proxy.size.height - 2 * bezel) / 100)
                    .clipShape(RoundedRectangle(cornerRadius: bezel * 0.5, style: .continuous))
                    .padding(bezel)
                standbyLight(diameter: bezel * 0.45)
                    .padding(.bottom, bezel * 0.28)
            }
        }
        .aspectRatio(16 / 9, contentMode: .fit)
        .shadow(color: Tokens.Color.shadow.color, radius: 12, y: 6)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .environment(\.colorScheme, .dark)
        .physicalDirection()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(description)
        .accessibilityValue(volumeDescription)
        .accessibilityAddTraits(.updatesFrequently)
        .accessibilityIdentifier("demo.screen")
        .task {
            for await screen in controller.screenUpdates() {
                tv = screen
            }
        }
        .task(id: tv?.receivedCommands) {
            await flashStandbyLight()
        }
    }

    /// The red light of a TV in standby; it flickers when a command arrives, as on a real TV.
    private func standbyLight(diameter: CGFloat) -> some View {
        Circle()
            .fill(Tokens.Color.tvStandbyLight.color)
            .frame(width: diameter, height: diameter)
            .opacity(tv?.isOn == false ? (isLightDimmed ? 0.2 : 1) : 0)
            .accessibilityHidden(true)
    }

    private func flashStandbyLight() async {
        guard tv?.isOn == false else { return }
        isLightDimmed = true
        try? await Task.sleep(for: .milliseconds(140))
        isLightDimmed = false
    }

    /// What VoiceOver says about the screen.
    private var description: Text {
        guard let tv, tv.isOn else { return Text(L10n.Demo.Screen.off) }
        if tv.isPictureOff {
            return Text(L10n.Demo.Screen.pictureOff)
        }
        switch tv.screen {
        case .home:
            return Text(L10n.Demo.Screen.home)
        case .input(.tv), .app(.liveTV):
            return Text(L10n.Demo.Screen.channel(tv.channel.number, name: tv.names.name(of: tv.channel.genre)))
        case .input(let input):
            return Text(L10n.Demo.Screen.noSignal(tv.names.name(of: input)))
        case .app(let app):
            return Text(tv.names.name(of: app))
        }
    }

    /// The volume, read after what is on screen; nothing while the TV is off.
    private var volumeDescription: Text {
        guard let tv, tv.isOn else { return Text(verbatim: "") }
        return tv.isMuted ? Text(L10n.Demo.Hud.muted) : Text(L10n.Demo.Hud.volume(tv.volume))
    }
}

/// The Demo TV's state as plain values, for UI tests only: `demo.volume` ("18"), `demo.muted`
/// ("true" or "false"), `demo.foregroundApp` (an app id such as "movies", or "home" or "off") and
/// `demo.lastCommand` ("key.volumeUp", "launchApp.movies"). The text is invisible. VoiceOver
/// users get the same from the screen's label and value, so the app adds this only in UI-test runs.
struct DemoTVTestState: View {
    let tv: DemoTVState

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            value(String(tv.volume), identifier: "demo.volume")
            value(String(tv.isMuted), identifier: "demo.muted")
            value(foregroundApp, identifier: "demo.foregroundApp")
            value(tv.lastCommand ?? "none", identifier: "demo.lastCommand")
        }
        .allowsHitTesting(false)
    }

    private var foregroundApp: String {
        guard tv.isOn else { return "off" }
        return tv.foregroundAppID ?? "home"
    }

    private func value(_ text: String, identifier: String) -> some View {
        Text(verbatim: text)
            .font(.system(size: 2))
            .foregroundStyle(.clear)
            .accessibilityIdentifier(identifier)
    }
}
