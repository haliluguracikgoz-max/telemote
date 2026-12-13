import DemoTV
import SwiftUI

/// A moving picture for programs and channels: drifting light over the program's colors and its
/// symbol. `phase` (seconds) drives the motion.
struct DemoScene: View {
    let palette: DemoPalette
    let symbol: String
    let phase: Double
    let unit: CGFloat

    var body: some View {
        ZStack {
            palette.gradient
            RadialGradient(
                colors: [palette.light.opacity(0.65), .clear],
                center: glowCenter,
                startRadius: 0,
                endRadius: 75 * unit
            )
            RadialGradient(
                colors: [.white.opacity(0.2), .clear],
                center: shineCenter,
                startRadius: 0,
                endRadius: 45 * unit
            )
            Image(systemName: symbol)
                .font(.system(size: 32 * unit, weight: .bold))
                .foregroundStyle(.white.opacity(0.16))
                .offset(x: CGFloat(sin(phase / 8)) * 6 * unit, y: CGFloat(cos(phase / 10)) * 3 * unit)
                .accessibilityHidden(true)
        }
    }

    /// The main light circles slowly around the middle of the picture.
    private var glowCenter: UnitPoint {
        let x: Double = 0.5 + 0.38 * cos(phase / 6)
        let y: Double = 0.45 + 0.3 * sin(phase / 9)
        return UnitPoint(x: CGFloat(x), y: CGFloat(y))
    }

    /// A smaller highlight drifts on a different path.
    private var shineCenter: UnitPoint {
        let x: Double = 0.5 + 0.4 * sin(phase / 11)
        let y: Double = 0.6 + 0.25 * cos(phase / 5)
        return UnitPoint(x: CGFloat(x), y: CGFloat(y))
    }
}

/// One photo of the slideshow: a landscape drawn in the photo's colors.
struct DemoPhoto: View {
    let index: Int
    let unit: CGFloat

    private static let symbols = [
        "mountain.2.fill", "sun.horizon.fill", "leaf.fill", "drop.fill", "snowflake", "building.2.fill",
        "tree.fill", "water.waves", "camera.macro", "moon.stars.fill", "cloud.sun.fill", "sparkles",
    ]

    var body: some View {
        let palette = DemoPalette(hue: Double(index % 12) / 12, saturation: 0.5)
        ZStack {
            LinearGradient(colors: [palette.light, palette.dark], startPoint: .top, endPoint: .bottom)
            Circle()
                .fill(.white.opacity(0.4))
                .frame(width: 20 * unit, height: 20 * unit)
                .offset(x: CGFloat(index % 3 - 1) * 45 * unit, y: -20 * unit)
            DemoHills(crest: 0.3 + Double(index % 4) * 0.1)
                .fill(palette.dark.opacity(0.85))
                .frame(height: 40 * unit)
                .frame(maxHeight: .infinity, alignment: .bottom)
            Image(systemName: Self.symbols[index % Self.symbols.count])
                .font(.system(size: 16 * unit, weight: .semibold))
                .foregroundStyle(.white.opacity(0.85))
                .offset(y: 6 * unit)
                .accessibilityHidden(true)
        }
    }
}

/// Rolling hills along the bottom of a photo. `crest` moves the first hilltop (0 to 1).
struct DemoHills: Shape {
    let crest: Double

    func path(in rect: CGRect) -> Path {
        var path = Path()
        path.move(to: CGPoint(x: rect.minX, y: rect.maxY))
        path.addLine(to: CGPoint(x: rect.minX, y: rect.minY + rect.height * 0.55))
        path.addQuadCurve(
            to: CGPoint(x: rect.minX + rect.width * 0.5, y: rect.minY + rect.height * 0.4),
            control: CGPoint(x: rect.minX + rect.width * CGFloat(crest), y: rect.minY)
        )
        path.addQuadCurve(
            to: CGPoint(x: rect.maxX, y: rect.minY + rect.height * 0.5),
            control: CGPoint(x: rect.minX + rect.width * 0.78, y: rect.minY + rect.height * 0.95)
        )
        path.addLine(to: CGPoint(x: rect.maxX, y: rect.maxY))
        path.closeSubpath()
        return path
    }
}

/// A level meter that dances while music plays and rests while it is paused.
struct DemoLevelMeter: View {
    let phase: Double
    let isPlaying: Bool
    let unit: CGFloat

    var body: some View {
        HStack(alignment: .bottom, spacing: 1.2 * unit) {
            ForEach(0..<7, id: \.self) { bar in
                Capsule()
                    .fill(.white.opacity(0.85))
                    .frame(width: 2.2 * unit, height: height(of: bar))
            }
        }
        .frame(height: 16 * unit, alignment: .bottom)
    }

    private func height(of bar: Int) -> CGFloat {
        guard isPlaying else { return 2 * unit }
        let wave = (sin(phase * (2.2 + Double(bar) * 0.7) + Double(bar)) + 1) / 2
        return (3 + 13 * CGFloat(wave)) * unit
    }
}

/// How far the program has played.
struct DemoProgressBar: View {
    let fraction: Double
    let unit: CGFloat

    var body: some View {
        GeometryReader { proxy in
            ZStack(alignment: .leading) {
                Capsule()
                    .fill(.white.opacity(0.25))
                Capsule()
                    .fill(.white)
                    .frame(width: max(unit, proxy.size.width * CGFloat(min(max(fraction, 0), 1))))
            }
        }
        .frame(height: unit)
    }
}

/// The playback controls a TV shows at the bottom of the picture: the state, the progress, and
/// the elapsed and total time.
struct DemoPlaybackBar: View {
    let playback: DemoPlayback
    let date: Date
    let unit: CGFloat
    var showsBackdrop = true

    var body: some View {
        let position = playback.position(at: date)
        let status = playback.status(at: date)
        VStack(alignment: .leading, spacing: 1.8 * unit) {
            HStack(spacing: 1.5 * unit) {
                Image(systemName: status.systemImage)
                    .accessibilityHidden(true)
                Text(status.title)
            }
            .font(.system(size: 3.6 * unit, weight: .semibold))
            DemoProgressBar(fraction: playback.duration > 0 ? position / playback.duration : 0, unit: unit)
            HStack {
                Text(Duration.seconds(position), format: playback.timeStyle())
                Spacer(minLength: unit)
                Text(Duration.seconds(playback.duration), format: playback.timeStyle())
            }
            .font(.system(size: 3 * unit, weight: .medium).monospacedDigit())
            .foregroundStyle(.white.opacity(0.8))
        }
        .foregroundStyle(.white)
        .padding(.horizontal, showsBackdrop ? 6 * unit : 0)
        .padding(.vertical, showsBackdrop ? 4 * unit : 0)
        .background {
            if showsBackdrop {
                LinearGradient(colors: [.clear, .black.opacity(0.75)], startPoint: .top, endPoint: .bottom)
            }
        }
    }
}
