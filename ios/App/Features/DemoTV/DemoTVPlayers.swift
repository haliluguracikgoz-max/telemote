import DemoTV
import SwiftUI

/// A live channel: its moving picture and the broadcaster's corner mark.
struct DemoLiveChannel: View {
    let channel: DemoChannel
    let unit: CGFloat

    var body: some View {
        TimelineView(.animation(minimumInterval: 0.05)) { context in
            DemoScene(
                palette: channel.genre.palette,
                symbol: channel.genre.systemImage,
                phase: context.date.timeIntervalSinceReferenceDate,
                unit: unit
            )
        }
        .overlay(alignment: .topTrailing) {
            Image(systemName: channel.genre.systemImage)
                .font(.system(size: 4.5 * unit, weight: .bold))
                .foregroundStyle(.white.opacity(0.75))
                .padding(5 * unit)
                .accessibilityHidden(true)
        }
        .id(channel.id)
        .transition(.opacity)
    }
}

/// An input with nothing connected to it.
struct DemoNoSignal: View {
    let inputName: String
    let unit: CGFloat

    var body: some View {
        ZStack {
            Color(white: 0.09)
            VStack(spacing: 2 * unit) {
                Image(systemName: "cable.connector")
                    .font(.system(size: 9 * unit))
                    .accessibilityHidden(true)
                Text(L10n.Demo.noSignal)
                    .font(.system(size: 6 * unit, weight: .semibold))
                Text(L10n.Demo.noSignalDetail(inputName))
                    .font(.system(size: 3.4 * unit))
                    .foregroundStyle(.white.opacity(0.7))
                    .multilineTextAlignment(.center)
            }
            .foregroundStyle(.white)
            .padding(.horizontal, 7 * unit)
            .padding(.vertical, 5 * unit)
            .background(.white.opacity(0.07), in: RoundedRectangle(cornerRadius: 2.5 * unit, style: .continuous))
        }
    }
}

/// A movie, series, sports or kids program. The picture moves with the playback position: it
/// freezes while paused and runs faster or backwards while seeking.
struct DemoVideoPlayer: View {
    let app: DemoApp
    let playback: DemoPlayback?
    let showsControls: Bool
    let unit: CGFloat

    var body: some View {
        TimelineView(.animation(minimumInterval: 0.05, paused: playback?.isPaused ?? true)) { context in
            ZStack(alignment: .bottom) {
                DemoScene(
                    palette: app.palette,
                    symbol: app.systemImage,
                    phase: playback?.position(at: context.date) ?? 0,
                    unit: unit
                )
                if showsControls, let playback {
                    DemoPlaybackBar(playback: playback, date: context.date, unit: unit)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
        }
    }
}

/// A song: the cover, a level meter that moves while it plays, and its progress.
struct DemoMusicPlayer: View {
    let app: DemoApp
    let playback: DemoPlayback?
    let unit: CGFloat

    var body: some View {
        TimelineView(.animation(minimumInterval: 0.08, paused: playback?.isPaused ?? true)) { context in
            HStack(spacing: 7 * unit) {
                cover
                VStack(alignment: .leading, spacing: 5 * unit) {
                    DemoLevelMeter(
                        phase: context.date.timeIntervalSinceReferenceDate,
                        isPlaying: playback?.isPaused == false,
                        unit: unit
                    )
                    if let playback {
                        DemoPlaybackBar(playback: playback, date: context.date, unit: unit, showsBackdrop: false)
                    }
                }
            }
            .padding(.horizontal, 9 * unit)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(DemoBackdrop(palette: app.palette))
        }
    }

    private var cover: some View {
        RoundedRectangle(cornerRadius: 3 * unit, style: .continuous)
            .fill(app.palette.gradient)
            .frame(width: 52 * unit, height: 52 * unit)
            .overlay {
                Image(systemName: app.systemImage)
                    .font(.system(size: 20 * unit, weight: .bold))
                    .foregroundStyle(.white.opacity(0.9))
                    .accessibilityHidden(true)
            }
            .shadow(color: .black.opacity(0.5), radius: 3 * unit, y: 1.5 * unit)
    }
}

/// The photo slideshow: one picture every few seconds, with its number while the controls show.
struct DemoSlideshow: View {
    let playback: DemoPlayback?
    let showsControls: Bool
    let unit: CGFloat

    private var slideCount: Int {
        guard let playback else { return 1 }
        return max(1, Int(playback.duration / DemoPlayback.slideLength))
    }

    var body: some View {
        TimelineView(.periodic(from: .now, by: 0.5)) { context in
            let slide = min(playback?.slide(at: context.date) ?? 0, slideCount - 1)
            ZStack(alignment: .bottom) {
                DemoPhoto(index: slide, unit: unit)
                    .id(slide)
                    .transition(.opacity)
                if showsControls, let playback {
                    caption(slide: slide, playback: playback, date: context.date)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
            .animation(.easeInOut(duration: 0.8), value: slide)
        }
    }

    private func caption(slide: Int, playback: DemoPlayback, date: Date) -> some View {
        let status = playback.status(at: date)
        return HStack(spacing: 2 * unit) {
            Image(systemName: status.systemImage)
                .accessibilityHidden(true)
            Text(status.title)
            Spacer(minLength: 2 * unit)
            Text(L10n.Demo.Playback.photo(slide + 1, total: slideCount))
        }
        .font(.system(size: 3.6 * unit, weight: .semibold))
        .foregroundStyle(.white)
        .padding(.horizontal, 6 * unit)
        .padding(.vertical, 4 * unit)
        .background(LinearGradient(colors: [.clear, .black.opacity(0.7)], startPoint: .top, endPoint: .bottom))
    }
}
