import DesignSystem
import RemoteCore
import RemoteFeature
import SwiftUI

/// The top of the remote: the TV's name, which opens the TV menu (the saved TVs, to switch to
/// another one, then "Add a TV"), and the settings button. The model sends these to the app as
/// `RemoteRoute`s; the app shows the screens.
struct RemoteTopBar: View {
    @Bindable var model: RemoteScreenModel

    var body: some View {
        HStack(spacing: Tokens.Spacing.md) {
            tvMenu
            Spacer(minLength: 0)
            settingsButton
        }
    }

    private var tvMenu: some View {
        Menu {
            Picker(selection: $model.selectedTVID) {
                ForEach(model.tvChoices) { tv in
                    // Names the user or the TV chose: data, not translatable strings.
                    Text(verbatim: tv.displayName)
                        .tag(tv.id)
                }
            } label: {
                Text(L10n.Remote.TopBar.yourTvs)
            }
            .pickerStyle(.inline)
            .accessibilityIdentifier("remote.tvMenu.tvs")
            Button {
                model.addTV()
            } label: {
                Label {
                    Text(L10n.Remote.TopBar.addTv)
                } icon: {
                    Image(systemName: "plus")
                        .accessibilityHidden(true)
                }
            }
            .accessibilityIdentifier("remote.tvMenu.addTV")
        } label: {
            HStack(spacing: Tokens.Spacing.xs) {
                // The name the user or the TV chose: data, not a translatable string.
                Text(verbatim: model.device.displayName)
                    .font(Tokens.Typography.headline.font)
                    .lineLimit(1)
                Image(systemName: "chevron.down")
                    .font(Tokens.Typography.footnote.font.weight(.semibold))
                    .accessibilityHidden(true)
            }
            .foregroundStyle(Tokens.Color.textPrimary.color)
            .frame(minHeight: Tokens.Size.minTouchTarget)
            .contentShape(Rectangle())
        }
        .accessibilityHint(Text(L10n.Remote.TopBar.tvMenuHint))
        .accessibilityIdentifier("remote.tvMenu")
    }

    private var settingsButton: some View {
        Button {
            model.openSettings()
        } label: {
            Image(systemName: "gearshape")
                .font(Tokens.Typography.body.font.weight(.semibold))
                .imageScale(.large)
                .foregroundStyle(Tokens.Color.textPrimary.color)
                .frame(minWidth: Tokens.Size.minTouchTarget, minHeight: Tokens.Size.minTouchTarget)
                .contentShape(Circle())
                .accessibilityLabel(Text(L10n.Remote.TopBar.settings))
        }
        .buttonStyle(.plain)
        .glassSurface(in: Circle(), isInteractive: true)
        .accessibilityIdentifier("remote.settings")
    }
}
