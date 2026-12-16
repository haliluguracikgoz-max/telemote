// Ported from ios/App/Features/Remote/RemoteControlsView.swift.
package app.telemote.features.remote

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.Gamepad
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.telemote.core.RemoteKey
import app.telemote.designsystem.CappedFontScale
import app.telemote.designsystem.DPadDirection
import app.telemote.designsystem.HapticPattern
import app.telemote.designsystem.RemoteButton
import app.telemote.designsystem.RemoteControlAction
import app.telemote.designsystem.RemoteDPad
import app.telemote.designsystem.RemoteKeyItem
import app.telemote.designsystem.RemoteKeyProminence
import app.telemote.designsystem.RemoteKeyRow
import app.telemote.designsystem.RemoteNumberPad
import app.telemote.designsystem.RemoteNumberPadAccessory
import app.telemote.designsystem.RemoteRocker
import app.telemote.designsystem.generated.Tokens
import app.telemote.designsystem.textStyle
import app.telemote.l10n.R as L10n

/**
 * The remote's keys, sized and arranged by [RemoteLayout]: the D-pad (or the number pad in its place)
 * with Back, Home and Menu, then the volume and channel rockers with the keys between them, the number
 * pad on tablets, and the media transport rows. Only keys the TV supports appear.
 */
@Composable
internal fun RemoteControlsView(
    viewModel: RemoteViewModel,
    state: RemoteScreenState,
    layout: RemoteLayout,
    padRequester: BringIntoViewRequester,
) {
    val spacing = layout.spacing.dp
    when (layout.arrangement) {
        RemoteLayout.Arrangement.Column -> Column(
            verticalArrangement = Arrangement.spacedBy(spacing),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Navigation(viewModel, state, layout, padRequester)
            Playback(viewModel, state, layout)
        }
        RemoteLayout.Arrangement.TwoColumns -> Row(
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(spacing),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Navigation(viewModel, state, layout, padRequester)
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(spacing),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Playback(viewModel, state, layout)
            }
        }
    }
}

// Navigation

@Composable
private fun Navigation(
    viewModel: RemoteViewModel,
    state: RemoteScreenState,
    layout: RemoteLayout,
    padRequester: BringIntoViewRequester,
) {
    val controls = state.controls
    Pad(viewModel, state, layout, Modifier.bringIntoViewRequester(padRequester))
    if (controls.navigationKeys.isNotEmpty()) {
        RemoteKeyRow(
            items = controls.navigationKeys.map { viewModel.keyItem(it) },
            keepsPhysicalDirection = false,
            keySize = layout.keySize.dp,
            spacing = layout.spacing.dp,
        )
    }
}

/** The D-pad, the number pad in its place, or OK alone. */
@Composable
private fun Pad(viewModel: RemoteViewModel, state: RemoteScreenState, layout: RemoteLayout, modifier: Modifier) {
    val controls = state.controls
    val showsNumberPad = controls.hasNumberPad &&
        layout.numberPad == RemoteLayout.NumberPadPlacement.SwapsWithDPad &&
        state.isNumberPadShown
    val padKind = when {
        showsNumberPad -> PadKind.NumberPad
        controls.hasDPad -> PadKind.DPad
        controls.hasSelect -> PadKind.Select
        else -> PadKind.None
    }
    AnimatedContent(
        targetState = padKind,
        // The number pad can be taller than its place in the layout (`numberPadFrameHeight`): it then
        // reaches into the gaps above and below that place, centered on it, so no other key moves. Its
        // keys keep their size, and the content keeps its whole height, so that no fade clips its rows.
        modifier = modifier
            .heightIn(max = layout.numberPadFrameHeight.dp)
            .wrapContentHeight(unbounded = true),
        transitionSpec = {
            val fast = tween<Float>(motionMillis(Tokens.Motion.fast))
            (fadeIn(fast) togetherWith fadeOut(fast)) using SizeTransform(clip = false)
        },
        contentAlignment = Alignment.Center,
        label = "remote.pad",
    ) { kind ->
        when (kind) {
            PadKind.NumberPad -> Box(
                Modifier.width(layout.dpadDiameter.dp).heightIn(min = layout.dpadDiameter.dp),
                contentAlignment = Alignment.Center,
            ) {
                NumberPad(viewModel, state, layout)
            }
            PadKind.DPad -> {
                val directions = DPadDirection.entries.associateWith { viewModel.controlAction(it.key) }
                RemoteDPad(
                    select = if (controls.hasSelect) viewModel.controlAction(RemoteKey.Select) else null,
                    selectTitle = stringResource(L10n.string.remote_key_select),
                    direction = { directions.getValue(it) },
                    diameter = layout.dpadDiameter.dp,
                )
            }
            PadKind.Select -> RemoteButton(
                action = viewModel.controlAction(RemoteKey.Select),
                modifier = Modifier.size(layout.keySize.dp),
                prominence = RemoteKeyProminence.Accent,
            ) {
                CappedFontScale {
                    Text(
                        text = stringResource(L10n.string.remote_key_select),
                        style = Tokens.Typography.headline.textStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            PadKind.None -> Unit
        }
    }
}

private enum class PadKind { NumberPad, DPad, Select, None }

// Volume, channels, number pad and transport

@Composable
private fun Playback(viewModel: RemoteViewModel, state: RemoteScreenState, layout: RemoteLayout) {
    val controls = state.controls
    val keySize = layout.keySize.dp
    val spacing = layout.spacing.dp
    if (controls.hasVolume || controls.hasChannel || layout.centerKeys.isNotEmpty()) {
        Row(horizontalArrangement = Arrangement.spacedBy(spacing), verticalAlignment = Alignment.CenterVertically) {
            if (controls.hasVolume) {
                Rocker(viewModel, L10n.string.remote_rocker_volume, RemoteKey.VolumeUp, RemoteKey.VolumeDown, keySize)
            }
            if (layout.centerKeys.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(spacing)) {
                    for (key in layout.centerKeys) {
                        CenterKey(viewModel, state, key, keySize)
                    }
                }
            }
            if (controls.hasChannel) {
                Rocker(viewModel, L10n.string.remote_rocker_channel, RemoteKey.ChannelUp, RemoteKey.ChannelDown, keySize)
            }
        }
    }
    if (controls.hasNumberPad && layout.numberPad == RemoteLayout.NumberPadPlacement.Inline) {
        NumberPad(viewModel, state, layout)
    }
    if (controls.transportKeys.isNotEmpty()) {
        RemoteKeyRow(
            items = controls.transportKeys.map { viewModel.keyItem(it) },
            keepsPhysicalDirection = true,
            keySize = keySize,
            spacing = spacing,
        )
    }
    if (controls.secondaryTransportKeys.isNotEmpty()) {
        RemoteKeyRow(
            items = controls.secondaryTransportKeys.map { viewModel.keyItem(it) },
            keepsPhysicalDirection = true,
            keySize = layout.secondaryKeySize.dp,
            spacing = spacing,
        )
    }
}

@Composable
private fun Rocker(viewModel: RemoteViewModel, caption: Int, increase: RemoteKey, decrease: RemoteKey, keySize: Dp) {
    RemoteRocker(
        caption = stringResource(caption),
        increase = viewModel.controlAction(increase),
        decrease = viewModel.controlAction(decrease),
        increaseIcon = increase.icon,
        decreaseIcon = decrease.icon,
        width = keySize,
        segmentHeight = keySize * (RemoteLayout.ROCKER_HEIGHT_IN_KEYS / 2).toFloat(),
    )
}

@Composable
private fun CenterKey(viewModel: RemoteViewModel, state: RemoteScreenState, key: RemoteCenterKey, keySize: Dp) {
    when (key) {
        RemoteCenterKey.Mute -> RemoteButton(
            icon = RemoteKey.Mute.icon,
            action = viewModel.controlAction(RemoteKey.Mute),
            modifier = Modifier.size(keySize),
        )
        RemoteCenterKey.NumberPadToggle -> {
            val isShown = state.isNumberPadShown
            RemoteButton(
                icon = if (isShown) Icons.Rounded.Gamepad else Icons.Rounded.Dialpad,
                action = RemoteControlAction(
                    label = stringResource(if (isShown) L10n.string.remote_key_show_dpad else L10n.string.remote_key_show_number_pad),
                    identifier = "remote.numberPadToggle",
                    haptic = HapticPattern.Selection,
                    onActivate = { viewModel.toggleNumberPad() },
                ),
                modifier = Modifier.size(keySize),
            )
        }
        RemoteCenterKey.PreviousChannel -> RemoteButton(
            icon = RemoteKey.PreviousChannel.icon,
            action = viewModel.controlAction(RemoteKey.PreviousChannel),
            modifier = Modifier.size(keySize),
        )
    }
}

/**
 * Digits, with previous channel and OK in the bottom corners when the TV has them (OK tunes a typed
 * channel at once on most TVs).
 */
@Composable
private fun NumberPad(viewModel: RemoteViewModel, state: RemoteScreenState, layout: RemoteLayout) {
    val controls = state.controls
    val digits = (0..9).map { viewModel.controlAction(RemoteKey.digit(it) ?: RemoteKey.Digit0) }
    RemoteNumberPad(
        digit = { digits[it] },
        keySize = layout.numberPadKeySize.dp,
        spacing = layout.numberPadSpacing.dp,
        bottomStart = if (controls.hasPreviousChannel) viewModel.accessory(RemoteKey.PreviousChannel) else null,
        bottomEnd = if (controls.hasSelect) viewModel.accessory(RemoteKey.Select) else null,
    )
}

@Composable
private fun RemoteViewModel.accessory(key: RemoteKey): RemoteNumberPadAccessory =
    RemoteNumberPadAccessory(icon = key.icon, action = controlAction(key))

/**
 * The design system action for [key]: the finger going down and up and the button's activation reach
 * the view model, which decides between a tap, a hold and a long press.
 */
@Composable
internal fun RemoteViewModel.controlAction(key: RemoteKey): RemoteControlAction {
    val label = key.label?.let { stringResource(it) }
    return remember(this, key, label) {
        RemoteControlAction(
            label = label,
            identifier = key.identifier,
            onPressChange = { isPressed -> press(key, isPressed) },
            onActivate = { activate(key) },
        )
    }
}

/** A key for a [RemoteKeyRow]. */
@Composable
internal fun RemoteViewModel.keyItem(key: RemoteKey): RemoteKeyItem =
    RemoteKeyItem(id = key.identifier, icon = key.icon, action = controlAction(key))
