import DemoTV
import DesignSystem
import SwiftUI

/// The Demo TV in its bezel: it shows, live, what the virtual TV shows as the remote drives it
/// (home screen, channels, apps, playback, quick settings and on-screen displays). Pass the same
/// controller the session uses (`DemoTVStation.shared.controller(for:)`).
///
/// The picture keeps its physical layout in every language, so the remote's left and right
/// arrows move the focus left and right on the screen. VoiceOver reads it as one element that
/// says what is on screen.
struct DemoTVScreen: View {
    private let controller: DemoTVController

    @State private var tv: DemoTVState?
    @State private var isLightDimmed = false

    init(controller: DemoTVController) {
        self.controller = controller
    }

    var body: some View {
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
        .accessibilityAddTraits(.updatesFrequently)
        .accessibilityIdentifier("demoTV.screen")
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
}
