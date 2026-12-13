import DesignSystem
import RemoteCore
import RemoteFeature
import SwiftUI

/// The remote's keys, sized and arranged by `RemoteLayout`: the D-pad (or the number pad in its
/// place) with Back, Home and Menu, then the volume and channel rockers with the keys between
/// them, the number pad on iPad, and the media transport rows. Only keys the TV supports appear.
struct RemoteControlsView: View {
    /// The scroll target of the D-pad and of the number pad in its place.
    static let padAnchor = "remote.pad"

    let model: RemoteScreenModel
    let layout: RemoteLayout

    private var controls: RemoteControls { model.controls }
    private var keySize: CGFloat { CGFloat(layout.keySize) }
    private var spacing: CGFloat { CGFloat(layout.spacing) }

    var body: some View {
        switch layout.arrangement {
        case .column:
            VStack(spacing: spacing) {
                navigation
                playback
            }
        case .twoColumns:
            HStack(alignment: .center, spacing: spacing) {
                VStack(spacing: spacing) {
                    navigation
                }
                .frame(maxWidth: .infinity)
                VStack(spacing: spacing) {
                    playback
                }
                .frame(maxWidth: .infinity)
            }
        }
    }

    // MARK: - Navigation

    private var showsNumberPadInPlaceOfDPad: Bool {
        controls.hasNumberPad && layout.numberPad == .swapsWithDPad && model.isNumberPadShown
    }

    @ViewBuilder
    private var navigation: some View {
        pad
            .id(Self.padAnchor)
        if !controls.navigationKeys.isEmpty {
            RemoteKeyRow(
                items: controls.navigationKeys.map { model.keyItem($0) },
                keySize: keySize,
                spacing: spacing,
                keepsPhysicalDirection: false
            )
        }
    }

    /// The D-pad, the number pad in its place, or OK alone.
    @ViewBuilder
    private var pad: some View {
        if showsNumberPadInPlaceOfDPad {
            numberPad
                .frame(width: CGFloat(layout.dpadDiameter), height: CGFloat(layout.dpadDiameter))
                .transition(.opacity)
        } else if controls.hasDPad {
            RemoteDPad(
                diameter: CGFloat(layout.dpadDiameter),
                select: controls.hasSelect ? model.controlAction(for: .select) : nil,
                selectTitle: L10n.Remote.Key.select
            ) { direction in
                model.controlAction(for: direction.key)
            }
            .transition(.opacity)
        } else if controls.hasSelect {
            RemoteButton(action: model.controlAction(for: .select), prominence: .accent) {
                Text(L10n.Remote.Key.select)
                    .font(Tokens.Typography.headline.font)
                    .lineLimit(1)
                    .minimumScaleFactor(0.6)
            }
            .frame(width: keySize, height: keySize)
        }
    }

    // MARK: - Volume, channels, number pad and transport

    @ViewBuilder
    private var playback: some View {
        if controls.hasVolume || controls.hasChannel || !layout.centerKeys.isEmpty {
            HStack(alignment: .center, spacing: spacing) {
                if controls.hasVolume {
                    rocker(L10n.Remote.Rocker.volume, increase: .volumeUp, decrease: .volumeDown)
                }
                if !layout.centerKeys.isEmpty {
                    VStack(spacing: spacing) {
                        ForEach(layout.centerKeys, id: \.self) { key in
                            centerKey(key)
                        }
                    }
                }
                if controls.hasChannel {
                    rocker(L10n.Remote.Rocker.channel, increase: .channelUp, decrease: .channelDown)
                }
            }
        }
        if controls.hasNumberPad, layout.numberPad == .inline {
            numberPad
        }
        if !controls.transportKeys.isEmpty {
            RemoteKeyRow(
                items: controls.transportKeys.map { model.keyItem($0) },
                keySize: keySize,
                spacing: spacing,
                keepsPhysicalDirection: true
            )
        }
        if !controls.secondaryTransportKeys.isEmpty {
            RemoteKeyRow(
                items: controls.secondaryTransportKeys.map { model.keyItem($0) },
                keySize: keySize * CGFloat(RemoteLayout.secondaryKeyScale),
                spacing: spacing,
                keepsPhysicalDirection: true
            )
        }
    }

    private func rocker(_ caption: LocalizedStringResource, increase: RemoteKey, decrease: RemoteKey) -> some View {
        RemoteRocker(
            caption: caption,
            increase: model.controlAction(for: increase),
            decrease: model.controlAction(for: decrease),
            increaseSystemImage: increase.systemImage,
            decreaseSystemImage: decrease.systemImage,
            width: keySize,
            segmentHeight: keySize * CGFloat(RemoteLayout.rockerHeightInKeys / 2)
        )
    }

    @ViewBuilder
    private func centerKey(_ key: RemoteCenterKey) -> some View {
        switch key {
        case .mute:
            RemoteButton(systemImage: RemoteKey.mute.systemImage, action: model.controlAction(for: .mute))
                .frame(width: keySize, height: keySize)
        case .numberPadToggle:
            RemoteButton(systemImage: model.isNumberPadShown ? "dpad.fill" : "circle.grid.3x3.fill", action: toggle)
                .frame(width: keySize, height: keySize)
        case .previousChannel:
            RemoteButton(
                systemImage: RemoteKey.previousChannel.systemImage,
                action: model.controlAction(for: .previousChannel)
            )
            .frame(width: keySize, height: keySize)
        }
    }

    /// Shows the number pad in place of the D-pad, or the D-pad again.
    private var toggle: RemoteControlAction {
        RemoteControlAction(
            label: model.isNumberPadShown ? L10n.Remote.Key.showDpad : L10n.Remote.Key.showNumberPad,
            identifier: "remote.numberPadToggle",
            haptic: .selection,
            onActivate: { model.toggleNumberPad() }
        )
    }

    /// Digits, with previous channel and OK in the bottom corners when the TV has them (OK tunes
    /// a typed channel at once on most TVs).
    private var numberPad: some View {
        RemoteNumberPad(
            keySize: CGFloat(layout.numberPadKeySize),
            spacing: CGFloat(layout.numberPadSpacing),
            bottomLeading: accessory(.previousChannel, isShown: controls.hasPreviousChannel),
            bottomTrailing: accessory(.select, isShown: controls.hasSelect)
        ) { digit in
            model.controlAction(for: RemoteKey.digit(digit) ?? .digit0)
        }
    }

    private func accessory(_ key: RemoteKey, isShown: Bool) -> RemoteNumberPadAccessory? {
        guard isShown else { return nil }
        return RemoteNumberPadAccessory(systemImage: key.systemImage, action: model.controlAction(for: key))
    }
}
