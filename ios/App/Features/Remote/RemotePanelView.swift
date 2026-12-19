import DesignSystem
import RemoteCore
import RemoteFeature
import SwiftUI

/// What the remote shows in place of its controls while they cannot be used: a spinner while it
/// connects for the first time, or why the TV cannot be used, with the next step (turn it on,
/// restart it, try again, pair again, get help).
struct RemotePanelView: View {
    let model: RemoteScreenModel
    let panel: RemotePanel

    var body: some View {
        if panel == .connecting {
            LoadingStateView(L10n.Remote.Panel.connecting(model.device.displayName))
        } else {
            // A long text can need more height than the remote leaves it, above all in landscape:
            // it then scrolls under the header instead of running over it and off the screen.
            ViewThatFits(in: .vertical) {
                explanation
                ScrollView {
                    explanation
                        .frame(maxWidth: .infinity)
                }
            }
        }
    }

    private var explanation: some View {
        VStack(spacing: Tokens.Spacing.lg) {
            Image(systemName: panel.systemImage)
                .font(Tokens.Typography.largeTitle.font)
                .foregroundStyle(Tokens.Color.textSecondary.color)
                .accessibilityHidden(true)
            VStack(spacing: Tokens.Spacing.sm) {
                if let title = panel.title {
                    Text(title)
                        .font(Tokens.Typography.title2.font)
                        .foregroundStyle(Tokens.Color.textPrimary.color)
                        .accessibilityAddTraits(.isHeader)
                }
                if let message = panel.message {
                    Text(message)
                        .font(Tokens.Typography.body.font)
                        .foregroundStyle(Tokens.Color.textSecondary.color)
                }
            }
            .multilineTextAlignment(.center)
            .fixedSize(horizontal: false, vertical: true)
            buttons
        }
        .frame(maxWidth: 440)
        .padding(.horizontal, Tokens.Spacing.lg)
    }

    @ViewBuilder
    private var buttons: some View {
        if panel.action != nil || panel.offersHelp {
            VStack(spacing: Tokens.Spacing.sm) {
                if let action = panel.action {
                    Button {
                        model.performPanelAction()
                    } label: {
                        Text(action.panelTitle)
                    }
                    .buttonStyle(.primary(isLoading: model.isBusy))
                    .disabled(model.isBusy)
                    .accessibilityIdentifier("remote.panel.action")
                }
                if panel.offersHelp {
                    Button {
                        model.troubleshoot()
                    } label: {
                        Text(L10n.Remote.Action.troubleshoot)
                    }
                    .buttonStyle(.tertiary)
                    .accessibilityIdentifier("remote.panel.help")
                }
            }
            .padding(.top, Tokens.Spacing.sm)
        }
    }
}
