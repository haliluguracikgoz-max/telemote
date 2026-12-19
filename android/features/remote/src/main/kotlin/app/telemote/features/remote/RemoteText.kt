// Ported from ios/App/Features/Remote/RemoteText.swift: labels, icons and tones for the remote's
// model types.
package app.telemote.features.remote

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Input
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Circle
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.SettingsInputAntenna
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorNode
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import app.telemote.core.RemoteKey
import app.telemote.designsystem.DPadDirection
import app.telemote.designsystem.StatusTone
import app.telemote.l10n.R as L10n

/** What TalkBack calls the key. Digits use their visible number; keys the remote does not show have none. */
@get:StringRes
internal val RemoteKey.label: Int?
    get() = when (this) {
        RemoteKey.Power -> L10n.string.remote_key_power
        RemoteKey.PowerOff -> L10n.string.remote_key_power_off
        RemoteKey.PowerOn -> L10n.string.remote_key_wake
        RemoteKey.Up -> L10n.string.remote_key_up
        RemoteKey.Down -> L10n.string.remote_key_down
        RemoteKey.Left -> L10n.string.remote_key_left
        RemoteKey.Right -> L10n.string.remote_key_right
        RemoteKey.Select -> L10n.string.remote_key_select
        RemoteKey.Back -> L10n.string.remote_key_back
        RemoteKey.Home -> L10n.string.remote_key_home
        RemoteKey.Menu -> L10n.string.remote_key_menu
        RemoteKey.VolumeUp -> L10n.string.remote_key_volume_up
        RemoteKey.VolumeDown -> L10n.string.remote_key_volume_down
        RemoteKey.Mute -> L10n.string.remote_key_mute
        RemoteKey.ChannelUp -> L10n.string.remote_key_channel_up
        RemoteKey.ChannelDown -> L10n.string.remote_key_channel_down
        RemoteKey.PreviousChannel -> L10n.string.remote_key_previous_channel
        RemoteKey.Play -> L10n.string.remote_key_play
        RemoteKey.Pause -> L10n.string.remote_key_pause
        RemoteKey.PlayPause -> L10n.string.remote_key_play_pause
        RemoteKey.Stop -> L10n.string.remote_key_stop
        RemoteKey.Rewind -> L10n.string.remote_key_rewind
        RemoteKey.FastForward -> L10n.string.remote_key_fast_forward
        RemoteKey.SkipBackward -> L10n.string.remote_key_skip_backward
        RemoteKey.SkipForward -> L10n.string.remote_key_skip_forward
        RemoteKey.Record -> L10n.string.remote_key_record
        RemoteKey.Input -> L10n.string.remote_key_source
        else -> null
    }

/**
 * The key's icon on the remote. Keys in rows that keep their physical direction (media transport)
 * are never mirrored; Back mirrors with the reading direction, as on iOS.
 */
internal val RemoteKey.icon: ImageVector
    get() = when (this) {
        RemoteKey.Power, RemoteKey.PowerOff, RemoteKey.PowerOn -> Icons.Rounded.PowerSettingsNew
        RemoteKey.Up, RemoteKey.ChannelUp -> Icons.Rounded.KeyboardArrowUp
        RemoteKey.Down, RemoteKey.ChannelDown -> Icons.Rounded.KeyboardArrowDown
        RemoteKey.Left -> Icons.AutoMirrored.Rounded.KeyboardArrowLeft
        RemoteKey.Right -> Icons.AutoMirrored.Rounded.KeyboardArrowRight
        RemoteKey.Select -> Icons.Rounded.Check
        RemoteKey.Back -> Icons.AutoMirrored.Rounded.Undo
        RemoteKey.Home -> Icons.Rounded.Home
        RemoteKey.Menu -> Icons.Rounded.Menu
        RemoteKey.VolumeUp -> Icons.Rounded.Add
        RemoteKey.VolumeDown -> Icons.Rounded.Remove
        RemoteKey.Mute -> Icons.AutoMirrored.Rounded.VolumeOff
        RemoteKey.PreviousChannel -> Icons.Rounded.History
        RemoteKey.Play -> Icons.Rounded.PlayArrow
        RemoteKey.Pause -> Icons.Rounded.Pause
        RemoteKey.PlayPause -> RemoteIcons.playPause
        RemoteKey.Stop -> Icons.Rounded.Stop
        RemoteKey.Rewind -> Icons.Rounded.FastRewind
        RemoteKey.FastForward -> Icons.Rounded.FastForward
        RemoteKey.SkipBackward -> Icons.Rounded.Replay
        RemoteKey.SkipForward -> RemoteIcons.skipForward
        RemoteKey.Record -> Icons.Rounded.FiberManualRecord
        RemoteKey.Input -> Icons.AutoMirrored.Rounded.Input
        else -> Icons.Rounded.Circle
    }

/**
 * The test tag UI tests find the key by: `remote.key.<the iOS raw value>`, as on iOS. The raw value
 * ("volumeUp") is the key's name with a lowercase first letter, as its serial name is.
 */
internal val RemoteKey.identifier: String
    get() = "remote.key.${name.replaceFirstChar { it.lowercaseChar() }}"

/** The arrow key this D-pad segment sends. */
internal val DPadDirection.key: RemoteKey
    get() = when (this) {
        DPadDirection.Up -> RemoteKey.Up
        DPadDirection.Right -> RemoteKey.Right
        DPadDirection.Down -> RemoteKey.Down
        DPadDirection.Left -> RemoteKey.Left
    }

@get:StringRes
internal val ConnectionChip.Status.title: Int
    get() = when (this) {
        ConnectionChip.Status.Connected -> L10n.string.remote_status_connected
        ConnectionChip.Status.Connecting -> L10n.string.remote_status_connecting
        ConnectionChip.Status.Reconnecting -> L10n.string.remote_status_reconnecting
        ConnectionChip.Status.Waking -> L10n.string.remote_status_waking
        ConnectionChip.Status.AcceptOnTv -> L10n.string.remote_status_accept_on_tv
        ConnectionChip.Status.Pairing -> L10n.string.remote_status_pairing
        ConnectionChip.Status.Asleep -> L10n.string.remote_status_asleep
        ConnectionChip.Status.Disconnected -> L10n.string.remote_status_disconnected
        ConnectionChip.Status.Paused -> L10n.string.remote_status_paused
        ConnectionChip.Status.Failed -> L10n.string.remote_status_failed
    }

internal val ConnectionChip.Tone.statusTone: StatusTone
    get() = when (this) {
        ConnectionChip.Tone.Positive -> StatusTone.Positive
        ConnectionChip.Tone.Progress -> StatusTone.Progress
        ConnectionChip.Tone.Attention -> StatusTone.Attention
        ConnectionChip.Tone.Critical -> StatusTone.Critical
        ConnectionChip.Tone.Inactive -> StatusTone.Inactive
    }

/** The chip's short button title. */
@get:StringRes
internal val ConnectionChip.Action.title: Int
    get() = when (this) {
        ConnectionChip.Action.Wake -> L10n.string.remote_action_wake
        ConnectionChip.Action.Reconnect -> L10n.string.remote_action_reconnect
        ConnectionChip.Action.PairAgain -> L10n.string.remote_action_pair_again
        ConnectionChip.Action.Troubleshoot -> L10n.string.remote_action_troubleshoot
    }

/** The title of the same action as a panel's main button. */
@get:StringRes
internal val ConnectionChip.Action.panelTitle: Int
    get() = if (this == ConnectionChip.Action.Wake) L10n.string.remote_key_wake else title

@get:StringRes
internal val RemoteIssue.message: Int
    get() = when (this) {
        RemoteIssue.Unreachable -> L10n.string.remote_issue_unreachable
        RemoteIssue.UnansweredPrompt -> L10n.string.remote_issue_unanswered_prompt
        RemoteIssue.PairingLost -> L10n.string.remote_issue_pairing_lost
        RemoteIssue.Unsupported -> L10n.string.remote_issue_unsupported
        RemoteIssue.LimitedMode -> L10n.string.remote_issue_limited_mode
        RemoteIssue.CertificateChanged -> L10n.string.remote_issue_certificate_changed
        RemoteIssue.UntrustedHost -> L10n.string.remote_issue_untrusted_host
        RemoteIssue.UnexpectedReply -> L10n.string.remote_issue_unexpected_reply
        RemoteIssue.PausedRemotely -> L10n.string.remote_issue_paused_remotely
    }

@get:StringRes
internal val RemoteToastMessage.text: Int
    get() = when (this) {
        is RemoteToastMessage.Issue -> issue.message
        RemoteToastMessage.InputNotSwitched -> L10n.string.remote_source_not_switched
    }

@get:StringRes
internal val RemoteIssueAction.title: Int
    get() = when (this) {
        RemoteIssueAction.Troubleshoot -> L10n.string.remote_action_troubleshoot
        RemoteIssueAction.PairAgain -> L10n.string.remote_action_pair_again
    }

@get:StringRes
internal val RemotePanel.title: Int?
    get() = when (this) {
        RemotePanel.Connecting -> null
        is RemotePanel.Asleep -> L10n.string.remote_panel_asleep_title
        is RemotePanel.AcceptOnTv ->
            if (button == TVPromptButton.Allow) L10n.string.remote_panel_allow_title else L10n.string.remote_panel_accept_title
        RemotePanel.PairingLost -> L10n.string.remote_panel_pairing_title
        RemotePanel.Paused -> L10n.string.remote_panel_paused_title
        RemotePanel.Unreachable -> L10n.string.remote_panel_failed_title
        is RemotePanel.UnansweredPrompt -> L10n.string.remote_panel_unanswered_title
        is RemotePanel.Problem -> L10n.string.remote_panel_problem_title
    }

@get:StringRes
internal val RemotePanel.message: Int?
    get() = when (this) {
        RemotePanel.Connecting -> null
        is RemotePanel.Asleep -> if (canWake) L10n.string.remote_panel_asleep_wake_body else L10n.string.remote_panel_asleep_body
        is RemotePanel.AcceptOnTv -> L10n.string.remote_panel_prompt_body
        RemotePanel.PairingLost -> L10n.string.remote_issue_pairing_lost
        RemotePanel.Paused -> L10n.string.remote_issue_paused_remotely
        RemotePanel.Unreachable -> L10n.string.remote_panel_unreachable_body
        is RemotePanel.UnansweredPrompt ->
            if (button == TVPromptButton.Allow) {
                L10n.string.remote_panel_unanswered_allow_body
            } else {
                L10n.string.remote_panel_unanswered_accept_body
            }
        is RemotePanel.Problem -> issue.message
    }

/** A decorative icon above the panel's title. */
internal val RemotePanel.icon: ImageVector
    get() = when (this) {
        RemotePanel.Connecting -> Icons.Rounded.SettingsInputAntenna
        is RemotePanel.Asleep -> Icons.Rounded.Bedtime
        is RemotePanel.AcceptOnTv -> Icons.Rounded.SettingsRemote
        RemotePanel.PairingLost -> Icons.Rounded.LinkOff
        RemotePanel.Paused -> Icons.Rounded.PauseCircleOutline
        RemotePanel.Unreachable -> Icons.Rounded.WifiOff
        is RemotePanel.UnansweredPrompt -> Icons.Rounded.HourglassEmpty
        is RemotePanel.Problem -> Icons.Rounded.Warning
    }

/** Icons the Material set does not have. */
internal object RemoteIcons {
    /** Play and pause in one key: a triangle and two bars. */
    val playPause: ImageVector by lazy {
        ImageVector.Builder(
            name = "Telemote.PlayPause",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        )
            .addPath(
                pathData = addPathNodes("M3,5.5v13c0,0.8 0.9,1.3 1.6,0.8l8.6,-6.5c0.5,-0.4 0.5,-1.2 0,-1.6L4.6,4.7C3.9,4.2 3,4.7 3,5.5z"),
                fill = SolidColor(Color.Black),
            )
            .addPath(pathData = addPathNodes("M15,5h2.4v14H15z"), fill = SolidColor(Color.Black))
            .addPath(pathData = addPathNodes("M19.6,5H22v14h-2.4z"), fill = SolidColor(Color.Black))
            .build()
    }

    /** Jump ahead: the Replay arrow turned the other way, as iOS's `goforward` is `gobackward` turned. */
    val skipForward: ImageVector by lazy { mirrored(Icons.Rounded.Replay, name = "Telemote.SkipForward") }

    /** [icon] flipped left to right, paths and fills unchanged. */
    private fun mirrored(icon: ImageVector, name: String): ImageVector {
        val builder = ImageVector.Builder(
            name = name,
            defaultWidth = icon.defaultWidth,
            defaultHeight = icon.defaultHeight,
            viewportWidth = icon.viewportWidth,
            viewportHeight = icon.viewportHeight,
        )
        builder.addGroup(name = "mirror", pivotX = icon.viewportWidth / 2, scaleX = -1f)
        addNodes(builder, icon.root)
        builder.clearGroup()
        return builder.build()
    }

    private fun addNodes(builder: ImageVector.Builder, group: VectorGroup) {
        for (node: VectorNode in group) {
            when (node) {
                is VectorPath -> builder.addPath(
                    pathData = node.pathData,
                    pathFillType = node.pathFillType,
                    name = node.name,
                    fill = node.fill,
                    fillAlpha = node.fillAlpha,
                    stroke = node.stroke,
                    strokeAlpha = node.strokeAlpha,
                    strokeLineWidth = node.strokeLineWidth,
                    strokeLineCap = node.strokeLineCap,
                    strokeLineJoin = node.strokeLineJoin,
                    strokeLineMiter = node.strokeLineMiter,
                )
                is VectorGroup -> {
                    builder.addGroup(
                        name = node.name,
                        rotate = node.rotation,
                        pivotX = node.pivotX,
                        pivotY = node.pivotY,
                        scaleX = node.scaleX,
                        scaleY = node.scaleY,
                        translationX = node.translationX,
                        translationY = node.translationY,
                        clipPathData = node.clipPathData,
                    )
                    addNodes(builder, node)
                    builder.clearGroup()
                }
            }
        }
    }
}
