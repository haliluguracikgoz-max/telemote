import DesignSystem
import RemoteCore
import SwiftUI

/// The remote's title: the active TV's name, which opens a menu with the saved TVs to switch to
/// and Add a TV. TV names are the user's or the TV's own, shown as they are.
struct TVMenu: View {
    let current: TVDevice
    let savedTVs: [TVDevice]
    let select: @MainActor (TVDevice) -> Void
    let addTV: @MainActor () -> Void

    var body: some View {
        Menu {
            Section {
                ForEach(savedTVs, id: \.id) { tv in
                    Button {
                        HapticEngine.shared.play(.selection)
                        select(tv)
                    } label: {
                        if tv.id == current.id {
                            Label {
                                Text(verbatim: tv.displayName)
                            } icon: {
                                Image(systemName: "checkmark")
                                    .accessibilityHidden(true)
                            }
                        } else {
                            Text(verbatim: tv.displayName)
                        }
                    }
                }
            } header: {
                Text(L10n.App.TvMenu.title)
            }
            // Verify variant A (#14): Add a TV in a section of its own, like the TV rows above, which
            // VoiceOver reads. At the menu's root, the row showed its title and icon on iOS 27.2 but
            // had no accessibility label or content (runs 49154760755, 49165052078 and 49179218389).
            Section {
                Button {
                    HapticEngine.shared.play(.keyPress)
                    addTV()
                } label: {
                    Label {
                        Text(String(localized: L10n.App.TvMenu.add))
                    } icon: {
                        Image(systemName: "plus")
                            .accessibilityHidden(true)
                    }
                }
            }
        } label: {
            HStack(spacing: Tokens.Spacing.xs) {
                Text(verbatim: current.displayName)
                    .font(Tokens.Typography.headline.font)
                    .lineLimit(1)
                Image(systemName: "chevron.down")
                    .font(Tokens.Typography.caption.font.weight(.semibold))
                    .accessibilityHidden(true)
            }
            .foregroundStyle(Tokens.Color.textPrimary.color)
        }
        .accessibilityHint(Text(L10n.App.TvMenu.hint))
        .accessibilityIdentifier("remote.tvMenu")
    }
}
