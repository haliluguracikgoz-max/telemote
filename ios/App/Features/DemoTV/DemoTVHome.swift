import DemoTV
import SwiftUI

/// The virtual TV's home screen: a banner for the focused app above a grid of app tiles. The
/// focus follows the remote's arrows; OK opens the focused app.
struct DemoTVHome: View {
    let tv: DemoTVState
    let unit: CGFloat

    private var apps: [DemoApp] { DemoApp.allCases }
    private var focusedApp: DemoApp {
        apps[min(max(tv.homeFocus, 0), apps.count - 1)]
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 3 * unit) {
            banner
            Text(L10n.Demo.Home.apps)
                .font(.system(size: 4.6 * unit, weight: .semibold))
                .foregroundStyle(.white.opacity(0.85))
            grid
        }
        .padding(.horizontal, 7 * unit)
        .padding(.vertical, 5 * unit)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(DemoBackdrop(palette: focusedApp.palette))
        .animation(.spring(duration: 0.3), value: tv.homeFocus)
    }

    /// The focused app, large: it changes as the focus moves.
    private var banner: some View {
        ZStack(alignment: .bottomLeading) {
            RoundedRectangle(cornerRadius: 3 * unit, style: .continuous)
                .fill(focusedApp.palette.gradient)
            Image(systemName: focusedApp.systemImage)
                .font(.system(size: 22 * unit, weight: .bold))
                .foregroundStyle(.white.opacity(0.22))
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .trailing)
                .padding(.trailing, 8 * unit)
                .accessibilityHidden(true)
            Text(tv.names.name(of: focusedApp))
                .font(.system(size: 7 * unit, weight: .bold))
                .foregroundStyle(.white)
                .lineLimit(1)
                .minimumScaleFactor(0.5)
                .padding(4 * unit)
        }
        .frame(height: 33 * unit)
        .id(focusedApp)
        .transition(.opacity)
    }

    private var grid: some View {
        let columns = Array(
            repeating: GridItem(.flexible(), spacing: 3.5 * unit),
            count: DemoTVState.homeColumns
        )
        return LazyVGrid(columns: columns, spacing: 3.5 * unit) {
            ForEach(apps, id: \.self) { app in
                DemoAppTile(app: app, name: tv.names.name(of: app), isFocused: app == focusedApp, unit: unit)
                    .frame(height: 19 * unit)
            }
        }
    }
}

/// An app tile on the virtual TV; the focused one grows and gets a white outline.
struct DemoAppTile: View {
    let app: DemoApp
    let name: String
    let isFocused: Bool
    let unit: CGFloat

    var body: some View {
        ZStack(alignment: .bottomLeading) {
            RoundedRectangle(cornerRadius: 2.4 * unit, style: .continuous)
                .fill(app.palette.gradient)
            Image(systemName: app.systemImage)
                .font(.system(size: 7.5 * unit, weight: .semibold))
                .foregroundStyle(.white)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .padding(.bottom, 4 * unit)
                .accessibilityHidden(true)
            Text(name)
                .font(.system(size: 3.2 * unit, weight: .semibold))
                .foregroundStyle(.white)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
                .padding(.horizontal, 2 * unit)
                .padding(.bottom, 1.6 * unit)
        }
        .overlay {
            RoundedRectangle(cornerRadius: 2.4 * unit, style: .continuous)
                .strokeBorder(.white, lineWidth: isFocused ? 0.7 * unit : 0)
        }
        .scaleEffect(isFocused ? 1.08 : 1)
        .shadow(color: .black.opacity(isFocused ? 0.5 : 0), radius: 2 * unit, y: unit)
        .zIndex(isFocused ? 1 : 0)
    }
}

/// A dark backdrop with a glow in the palette's color, behind the home and search screens.
struct DemoBackdrop: View {
    let palette: DemoPalette

    var body: some View {
        ZStack {
            Color(white: 0.07)
            RadialGradient(
                colors: [palette.dark.opacity(0.9), .clear],
                center: .topTrailing,
                startRadius: 0,
                endRadius: 600
            )
        }
    }
}
