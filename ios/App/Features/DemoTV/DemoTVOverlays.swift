import DemoTV
import SwiftUI

/// The on-screen display a key brings up for a moment: the volume, the channel banner or the
/// input's name. Playback controls belong to the players.
struct DemoHUDView: View {
    let kind: DemoHUD.Kind
    let tv: DemoTVState
    let unit: CGFloat

    var body: some View {
        switch kind {
        case .volume:
            volume
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
                .padding(.bottom, 7 * unit)
        case .channel:
            channelBanner
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
                .padding(5 * unit)
        case .input:
            inputBanner
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                .padding(5 * unit)
        case .playback:
            EmptyView()
        }
    }

    private var volume: some View {
        HStack(spacing: 2.5 * unit) {
            Image(systemName: tv.isMuted ? "speaker.slash.fill" : "speaker.wave.2.fill")
                .frame(width: 6 * unit)
                .accessibilityHidden(true)
            if tv.isMuted {
                Text(L10n.Demo.Hud.muted)
            } else {
                DemoProgressBar(fraction: Double(tv.volume) / Double(DemoTVState.maximumVolume), unit: unit)
                    .frame(width: 42 * unit)
                Text(tv.volume, format: .number)
                    .monospacedDigit()
                    .frame(minWidth: 6 * unit, alignment: .trailing)
            }
        }
        .font(.system(size: 4 * unit, weight: .semibold))
        .foregroundStyle(.white)
        .padding(.horizontal, 4 * unit)
        .padding(.vertical, 2.5 * unit)
        .background(.black.opacity(0.6), in: Capsule())
    }

    private var channelBanner: some View {
        HStack(spacing: 4 * unit) {
            Text(tv.channel.number, format: .number)
                .font(.system(size: 10 * unit, weight: .bold))
                .monospacedDigit()
            Rectangle()
                .fill(.white.opacity(0.4))
                .frame(width: 0.4 * unit, height: 9 * unit)
            Image(systemName: tv.channel.genre.systemImage)
                .font(.system(size: 6 * unit, weight: .semibold))
                .accessibilityHidden(true)
            Text(tv.names.name(of: tv.channel.genre))
                .font(.system(size: 5 * unit, weight: .semibold))
                .lineLimit(1)
                .minimumScaleFactor(0.6)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 5 * unit)
        .padding(.vertical, 3 * unit)
        .background(.black.opacity(0.6), in: RoundedRectangle(cornerRadius: 2.5 * unit, style: .continuous))
    }

    @ViewBuilder
    private var inputBanner: some View {
        if let input = tv.input {
            HStack(spacing: 2 * unit) {
                Image(systemName: "tv.and.mediabox")
                    .accessibilityHidden(true)
                Text(tv.names.name(of: input))
            }
            .font(.system(size: 4.5 * unit, weight: .semibold))
            .foregroundStyle(.white)
            .padding(.horizontal, 4 * unit)
            .padding(.vertical, 2.5 * unit)
            .background(.black.opacity(0.6), in: Capsule())
        }
    }
}

/// The quick settings panel the Menu key opens: picture mode, input and picture off. The remote's
/// up and down arrows move the focus, left and right change the picture mode, OK picks.
struct DemoMenuPanel: View {
    let menu: DemoMenu
    let tv: DemoTVState
    let unit: CGFloat

    var body: some View {
        VStack(alignment: .leading, spacing: 2 * unit) {
            Text(L10n.Demo.Menu.title)
                .font(.system(size: 5 * unit, weight: .bold))
                .padding(.bottom, 2 * unit)
            row(.pictureMode, title: L10n.Demo.Menu.pictureMode) {
                Text(tv.pictureMode.title)
            }
            row(.input, title: L10n.Demo.Menu.input) {
                if let input = tv.input {
                    Text(tv.names.name(of: input))
                }
            }
            row(.pictureOff, title: L10n.Demo.Menu.pictureOff) {
                EmptyView()
            }
            Spacer(minLength: 0)
        }
        .foregroundStyle(.white)
        .padding(5 * unit)
        .frame(width: 70 * unit)
        .frame(maxHeight: .infinity)
        .background(.black.opacity(0.78))
        .frame(maxWidth: .infinity, alignment: .trailing)
        .animation(.easeInOut(duration: 0.15), value: menu.focus)
    }

    private func row<Value: View>(
        _ item: DemoMenu.Item,
        title: LocalizedStringResource,
        @ViewBuilder value: () -> Value
    ) -> some View {
        let isFocused = menu.focus == item
        return HStack(spacing: 2 * unit) {
            Text(title)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
            Spacer(minLength: 2 * unit)
            value()
                .lineLimit(1)
                .foregroundStyle(isFocused ? Color.black.opacity(0.6) : Color.white.opacity(0.7))
        }
        .font(.system(size: 3.8 * unit, weight: .semibold))
        .foregroundStyle(isFocused ? Color.black : Color.white)
        .padding(.horizontal, 3 * unit)
        .padding(.vertical, 2.4 * unit)
        .background(
            isFocused ? Color.white : Color.white.opacity(0.08),
            in: RoundedRectangle(cornerRadius: 1.6 * unit, style: .continuous)
        )
    }
}

/// The channel number being typed on the number pad, in the corner until the TV tunes it.
struct DemoTypedDigits: View {
    let digits: String
    let unit: CGFloat

    var body: some View {
        Text(digits)
            .font(.system(size: 10 * unit, weight: .bold))
            .monospacedDigit()
            .foregroundStyle(.white)
            .padding(.horizontal, 4 * unit)
            .padding(.vertical, 1.5 * unit)
            .background(.black.opacity(0.6), in: RoundedRectangle(cornerRadius: 2 * unit, style: .continuous))
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
            .padding(5 * unit)
    }
}
