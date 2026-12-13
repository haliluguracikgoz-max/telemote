import DemoTV
import SwiftUI

/// The virtual TV's search: a field the phone's keyboard types into and the apps that match. The
/// remote's left and right arrows move along the results; OK opens the focused one.
struct DemoSearchScreen: View {
    let tv: DemoTVState
    let unit: CGFloat

    var body: some View {
        VStack(alignment: .leading, spacing: 4 * unit) {
            field
            Text(tv.searchText.isEmpty ? L10n.Demo.Search.suggestions : L10n.Demo.Search.results)
                .font(.system(size: 4.4 * unit, weight: .semibold))
                .foregroundStyle(.white.opacity(0.85))
            results
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 7 * unit)
        .padding(.vertical, 6 * unit)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(DemoBackdrop(palette: DemoApp.search.palette))
        .animation(.spring(duration: 0.25), value: tv.searchFocus)
    }

    private var field: some View {
        HStack(spacing: 2.5 * unit) {
            Image(systemName: "magnifyingglass")
                .foregroundStyle(.white.opacity(0.7))
                .accessibilityHidden(true)
            if tv.searchText.isEmpty {
                Text(L10n.Demo.Search.placeholder)
                    .foregroundStyle(.white.opacity(0.5))
            } else {
                Text(tv.searchText)
                    .foregroundStyle(.white)
            }
            if tv.isTextFieldFocused {
                DemoCursor(height: 5.5 * unit)
            }
            Spacer(minLength: 0)
        }
        .font(.system(size: 4.6 * unit, weight: .medium))
        .lineLimit(1)
        .padding(.horizontal, 4 * unit)
        .frame(height: 11 * unit)
        .background(.white.opacity(0.12), in: RoundedRectangle(cornerRadius: 2.5 * unit, style: .continuous))
    }

    @ViewBuilder
    private var results: some View {
        let apps = tv.searchResults
        if apps.isEmpty {
            Text(L10n.Demo.Search.noResults(tv.searchText))
                .font(.system(size: 4 * unit))
                .foregroundStyle(.white.opacity(0.7))
                .padding(.top, 2 * unit)
        } else {
            let columns = Array(
                repeating: GridItem(.flexible(), spacing: 3.5 * unit),
                count: DemoTVState.homeColumns
            )
            LazyVGrid(columns: columns, spacing: 3.5 * unit) {
                ForEach(apps, id: \.self) { app in
                    DemoAppTile(
                        app: app,
                        name: tv.names.name(of: app),
                        isFocused: apps.firstIndex(of: app) == tv.searchFocus,
                        unit: unit
                    )
                    .frame(height: 18 * unit)
                }
            }
        }
    }
}

/// The blinking text cursor of a focused field.
struct DemoCursor: View {
    let height: CGFloat

    var body: some View {
        TimelineView(.periodic(from: .now, by: 0.5)) { context in
            let isVisible = Int(context.date.timeIntervalSinceReferenceDate * 2).isMultiple(of: 2)
            Rectangle()
                .fill(.white)
                .frame(width: max(1, height / 9), height: height)
                .opacity(isVisible ? 1 : 0)
        }
    }
}
