import DesignSystem
import RemoteCore
import RemoteFeature
import SwiftUI
import UIKit

/// The remote for one TV: the connection chip, the Source key and the power key, then the controls
/// the TV supports (D-pad, Back, Home and Menu, volume and channel rockers, number pad, media
/// transport), arranged for portrait and landscape phones and for iPad. While the controls cannot
/// be used, a panel says why and offers the next step. A failed press shows an inline toast with
/// the error haptic. On a TV that lists its inputs, the Source key opens them as a sheet (#27).
///
/// Create the model once per TV, not in a `body`, and keep it current from the session:
///
/// ```swift
/// RemoteScreen(model: remoteModel)  // RemoteScreenModel(device:, sink: SessionCommandSink(session:))
///     .task { await remoteModel.follow(session.stateUpdates()) }
/// ```
///
/// Give the model the app's `ReviewPrompter` (`reviewPrompter:`): the screen then asks for an App
/// Store rating with Apple's prompt when the prompter says so (#23).
///
/// Pass a companion (the Demo TV screen) to show it above the remote in portrait and beside it in
/// landscape. The layout fits whatever space it gets: the app's navigation bar (TV menu,
/// settings) and a banner above it (`safeAreaInset(edge: .top)`) only make the keys smaller.
struct RemoteScreen<Companion: View>: View {
    private let model: RemoteScreenModel
    private let companion: Companion?

    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityVoiceOverEnabled) private var isVoiceOverRunning
    @Environment(\.scenePhase) private var scenePhase

    /// The design tokens the layout scales from.
    static var metrics: RemoteMetrics {
        RemoteMetrics(
            keySize: Tokens.Size.remoteButton,
            dpadDiameter: Tokens.Size.dpadDiameter,
            spacing: Tokens.Spacing.xl,
            minimumKeySize: Tokens.Size.minTouchTarget,
            minimumDPadDiameter: DPadGeometry.minimumDiameter
        )
    }

    init(model: RemoteScreenModel) where Companion == EmptyView {
        self.model = model
        companion = nil
    }

    init(model: RemoteScreenModel, @ViewBuilder companion: () -> Companion) {
        self.model = model
        self.companion = companion()
    }

    var body: some View {
        GeometryReader { proxy in
            arrangement(layout(for: proxy.size), in: proxy.size)
        }
        .padding(.horizontal, Tokens.Spacing.lg)
        .padding(.vertical, Tokens.Spacing.md)
        .screenBackground()
        .overlay(alignment: .bottom) { toastOverlay }
        .animation(.easeInOut(duration: Tokens.Motion.normal), value: model.visibleToast)
        .animation(.easeInOut(duration: Tokens.Motion.fast), value: model.isNumberPadShown)
        .animation(.easeInOut(duration: Tokens.Motion.normal), value: model.panel)
        .onAppear { HapticEngine.shared.prepare() }
        .onDisappear { model.releaseAll() }
        .onChange(of: scenePhase) { _, phase in
            if phase != .active {
                model.releaseAll()
            }
            if phase == .background {
                model.didEnterBackground()
            }
        }
        .onChange(of: isVoiceOverRunning, initial: true) { _, isRunning in
            model.setKeepsToastsVisible(isRunning)
        }
        .onChange(of: model.failureCount) {
            HapticEngine.shared.play(.error)
            announceHiddenToast()
        }
        .onChange(of: model.longPressCount) { HapticEngine.shared.play(.firmPress) }
        .modifier(RemoteReviewRequest(model: model))
        .modifier(RemoteSourceSheet(model: model))
    }

    // MARK: - Layout

    private func layout(for size: CGSize) -> RemoteLayout {
        RemoteLayout(
            RemoteLayoutInput(
                width: size.width,
                height: size.height,
                isRegularWidth: horizontalSizeClass == .regular,
                isRegularHeight: verticalSizeClass == .regular,
                isAccessibilityTextSize: dynamicTypeSize.isAccessibilitySize,
                hasCompanion: companion != nil
            ),
            controls: model.controls,
            metrics: Self.metrics
        )
    }

    @ViewBuilder
    private func arrangement(_ layout: RemoteLayout, in size: CGSize) -> some View {
        let spacing = CGFloat(layout.spacing)
        let fraction = CGFloat(layout.companionFraction)
        switch layout.companion {
        case .hidden:
            remote(layout)
                .frame(width: size.width, height: size.height)
        case .above:
            VStack(spacing: spacing) {
                companionView
                    .frame(height: max(0, size.height * fraction - spacing))
                remote(layout)
                    .frame(maxHeight: .infinity)
            }
            .frame(width: size.width, height: size.height)
        case .leading:
            HStack(spacing: spacing) {
                companionView
                    .frame(width: max(0, size.width * fraction - spacing))
                remote(layout)
                    .frame(maxWidth: .infinity)
            }
            .frame(width: size.width, height: size.height)
        }
    }

    @ViewBuilder
    private var companionView: some View {
        if let companion {
            companion
        }
    }

    @ViewBuilder
    private func remote(_ layout: RemoteLayout) -> some View {
        if layout.scrolls {
            // Only accessibility text sizes and very small windows scroll: a scroll view delays
            // the press state a little while it tells taps from scrolls.
            ScrollViewReader { proxy in
                ScrollView {
                    remoteStack(layout)
                        .padding(.bottom, Tokens.Spacing.xxxl)
                }
                .scrollBounceBehavior(.basedOnSize)
                .onChange(of: model.isNumberPadShown) {
                    // The number pad key sits below the D-pad, so the pad that takes the D-pad's
                    // place (or the D-pad again) would open out of view: bring it into view.
                    withAnimation(.easeInOut(duration: Tokens.Motion.normal)) {
                        proxy.scrollTo(RemoteControlsView.padAnchor, anchor: .top)
                    }
                }
            }
        } else {
            remoteStack(layout)
        }
    }

    private func remoteStack(_ layout: RemoteLayout) -> some View {
        VStack(spacing: CGFloat(layout.spacing)) {
            RemoteHeader(model: model, keySize: CGFloat(layout.keySize))
            if let panel = model.panel {
                RemotePanelView(model: model, panel: panel)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .transition(.opacity)
            } else {
                RemoteControlsView(model: model, layout: layout)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .transition(.opacity)
            }
        }
    }

    // MARK: - Toast

    /// VoiceOver reads a toast as it appears. When the panel explains the failure instead, it reads
    /// the panel's text.
    private func announceHiddenToast() {
        guard model.toast != nil, model.visibleToast == nil, let message = model.panel?.message else { return }
        UIAccessibility.post(notification: .announcement, argument: String(localized: message))
    }

    @ViewBuilder
    private var toastOverlay: some View {
        if let toast = model.visibleToast {
            InlineToast(
                style: .error,
                message: toast.message.text,
                action: toast.action.map { action in
                    LabeledAction(action.title) { model.performToastAction() }
                },
                dismiss: LabeledAction(L10n.Remote.Toast.dismiss) { model.dismissToast() }
            )
            .id(toast.id)
            .frame(maxWidth: 560)
            .padding(.horizontal, Tokens.Spacing.lg)
            .padding(.bottom, Tokens.Spacing.lg)
            .transition(.move(edge: .bottom).combined(with: .opacity))
        }
    }
}

/// The chip that says how the connection is doing (with its button, while the controls are
/// shown), the Source key (#27) and the power key. At accessibility text sizes the chip takes a
/// line of its own, above the keys.
struct RemoteHeader: View {
    let model: RemoteScreenModel
    let keySize: CGFloat

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        Group {
            if dynamicTypeSize.isAccessibilitySize {
                // At these sizes the chip's words and the Source key's do not fit on one line:
                // on two lines neither is cut short. The remote scrolls at these sizes anyway.
                VStack(alignment: .leading, spacing: Tokens.Spacing.md) {
                    statusChip
                    if model.sourceButton != nil || model.powerButton != nil {
                        HStack(spacing: Tokens.Spacing.md) {
                            Spacer(minLength: 0)
                            keys
                        }
                    }
                }
            } else {
                HStack(spacing: Tokens.Spacing.md) {
                    statusChip
                    Spacer(minLength: 0)
                    keys
                }
            }
        }
        .frame(minHeight: keySize)
    }

    private var statusChip: some View {
        let chip = model.chip
        return StatusChip(chip.status.title, tone: chip.tone.statusTone, action: chipAction(chip))
            .accessibilityIdentifier("remote.status")
    }

    @ViewBuilder
    private var keys: some View {
        if let source = model.sourceButton {
            RemoteSourceKey(model: model, source: source, keySize: keySize)
        }
        if let power = model.powerButton {
            RemoteButton(systemImage: "power", action: powerAction(power), prominence: .destructive)
                .frame(width: keySize, height: keySize)
        }
    }

    /// A panel offers its own buttons: the chip keeps its button only while the controls show.
    private func chipAction(_ chip: ConnectionChip) -> LabeledAction? {
        guard model.panel == nil, let action = chip.action else { return nil }
        return LabeledAction(action.title) { model.performChipAction() }
    }

    private func powerAction(_ power: PowerButton) -> RemoteControlAction {
        RemoteControlAction(
            label: powerLabel(power),
            identifier: "remote.power",
            haptic: .firmPress,
            onActivate: { model.activatePowerButton() }
        )
    }

    private func powerLabel(_ power: PowerButton) -> LocalizedStringResource {
        switch power {
        case .key(let key): key.label ?? L10n.Remote.Key.power
        case .wake: L10n.Remote.Key.wake
        }
    }
}
