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
            // No accessibility identifier: while this Button had one, iOS 27.2 gave the row no label,
            // so VoiceOver and UI tests found an empty row (#14). UI tests find it by its title.
            Button {
                HapticEngine.shared.play(.keyPress)
                addTV()
            } label: {
                Label {
                    Text(L10n.App.TvMenu.add)
                } icon: {
                    Image(systemName: "plus")
                        .accessibilityHidden(true)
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
