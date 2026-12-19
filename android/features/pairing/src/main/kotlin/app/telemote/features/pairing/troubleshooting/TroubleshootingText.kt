package app.telemote.features.pairing.troubleshooting

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Numbers
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VpnLock
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.ui.graphics.vector.ImageVector
import app.telemote.features.pairing.TVBrandFamily
import app.telemote.l10n.R

/** One block of instructions inside a troubleshooting item. */
internal sealed interface TroubleshootingInstruction {
    data class Paragraph(val text: Int) : TroubleshootingInstruction

    /** Numbered steps. */
    data class Steps(val steps: List<Int>) : TroubleshootingInstruction

    /** Roku's "Control by mobile apps" setting, step by step. */
    data object RokuGuide : TroubleshootingInstruction
}

/**
 * The instructions for one brand. [heading] names the brand while the TV is not known yet (the
 * center then lists every brand); null when the instructions apply to this TV or to any TV.
 */
internal data class TroubleshootingSection(val heading: Int?, val instructions: List<TroubleshootingInstruction>) {
    companion object {
        /** Instructions that do not depend on the brand. */
        fun general(instruction: TroubleshootingInstruction): List<TroubleshootingSection> =
            listOf(TroubleshootingSection(heading = null, instructions = listOf(instruction)))

        /** One section for the TV's brand, or one per brand with a heading when it is not known. */
        fun perBrand(
            brand: TVBrandFamily?,
            instructions: (TVBrandFamily) -> List<TroubleshootingInstruction>,
        ): List<TroubleshootingSection> =
            if (brand == null) {
                TVBrandFamily.entries.map { TroubleshootingSection(it.heading, instructions(it)) }
            } else {
                listOf(TroubleshootingSection(heading = null, instructions = instructions(brand)))
            }
    }
}

internal val TroubleshootingTopic.title: Int
    get() = when (this) {
        TroubleshootingTopic.LocalNetworkPermission -> R.string.troubleshooting_local_network_title
        TroubleshootingTopic.SameNetwork -> R.string.troubleshooting_same_network_title
        is TroubleshootingTopic.TvPower -> R.string.troubleshooting_power_title
        is TroubleshootingTopic.RestartTv -> R.string.troubleshooting_restart_tv_title
        is TroubleshootingTopic.TvSettings -> R.string.troubleshooting_tv_settings_title
        TroubleshootingTopic.ClientIsolation -> R.string.troubleshooting_client_isolation_title
        TroubleshootingTopic.Vpn -> R.string.troubleshooting_vpn_title
        is TroubleshootingTopic.FindIpAddress -> R.string.troubleshooting_find_ip_title
        TroubleshootingTopic.PairAgain -> R.string.troubleshooting_pair_again_title
    }

/** Why the item matters, shown above its instructions. */
internal val TroubleshootingTopic.summary: Int
    get() = when (this) {
        TroubleshootingTopic.LocalNetworkPermission -> R.string.troubleshooting_local_network_body
        TroubleshootingTopic.SameNetwork -> R.string.troubleshooting_same_network_body
        is TroubleshootingTopic.TvPower -> R.string.troubleshooting_power_body
        is TroubleshootingTopic.RestartTv -> R.string.troubleshooting_restart_tv_body
        is TroubleshootingTopic.TvSettings -> R.string.troubleshooting_tv_settings_body
        TroubleshootingTopic.ClientIsolation -> R.string.troubleshooting_client_isolation_body
        TroubleshootingTopic.Vpn -> R.string.troubleshooting_vpn_body
        is TroubleshootingTopic.FindIpAddress -> R.string.troubleshooting_find_ip_body
        TroubleshootingTopic.PairAgain -> R.string.troubleshooting_pair_again_body
    }

/**
 * What to do, per brand where the TV's menus differ. The phone's own steps use the Android texts
 * (`troubleshooting.android_*`): Android's settings are named and laid out differently from iOS.
 */
internal val TroubleshootingTopic.sections: List<TroubleshootingSection>
    get() = when (this) {
        TroubleshootingTopic.LocalNetworkPermission ->
            TroubleshootingSection.general(
                TroubleshootingInstruction.Paragraph(R.string.troubleshooting_android_local_network_step),
            )
        TroubleshootingTopic.SameNetwork ->
            TroubleshootingSection.general(
                TroubleshootingInstruction.Steps(
                    listOf(
                        R.string.troubleshooting_android_same_network_step_phone,
                        R.string.troubleshooting_same_network_step_tv,
                        R.string.troubleshooting_same_network_step_band,
                    ),
                ),
            )
        is TroubleshootingTopic.TvPower ->
            TroubleshootingSection.perBrand(brand) { listOf(TroubleshootingInstruction.Paragraph(it.powerInstruction)) }
        is TroubleshootingTopic.RestartTv ->
            if (brand != null) {
                TroubleshootingSection.general(
                    TroubleshootingInstruction.Steps(
                        listOf(brand.restartInstruction, R.string.troubleshooting_restart_tv_step_test),
                    ),
                )
            } else {
                // What happens next comes first: nobody reads past the instructions of their own brand.
                TroubleshootingSection.general(
                    TroubleshootingInstruction.Paragraph(R.string.troubleshooting_restart_tv_after_restart),
                ) + TroubleshootingSection.perBrand(null) {
                    listOf(TroubleshootingInstruction.Paragraph(it.restartInstruction))
                }
            }
        is TroubleshootingTopic.TvSettings -> TroubleshootingSection.perBrand(brand) { it.settingsInstructions }
        TroubleshootingTopic.ClientIsolation ->
            TroubleshootingSection.general(
                TroubleshootingInstruction.Paragraph(R.string.troubleshooting_client_isolation_step),
            )
        TroubleshootingTopic.Vpn ->
            TroubleshootingSection.general(TroubleshootingInstruction.Paragraph(R.string.troubleshooting_android_vpn_step))
        is TroubleshootingTopic.FindIpAddress ->
            TroubleshootingSection.perBrand(brand) { listOf(TroubleshootingInstruction.Paragraph(it.findIpInstruction)) }
        TroubleshootingTopic.PairAgain -> emptyList()
    }

/** A Material icon for the item's header. */
internal val TroubleshootingTopic.icon: ImageVector
    get() = when (this) {
        TroubleshootingTopic.LocalNetworkPermission -> Icons.Rounded.Lan
        TroubleshootingTopic.SameNetwork -> Icons.Rounded.Wifi
        is TroubleshootingTopic.TvPower -> Icons.Rounded.PowerSettingsNew
        is TroubleshootingTopic.RestartTv -> Icons.Rounded.RestartAlt
        is TroubleshootingTopic.TvSettings -> Icons.Rounded.Settings
        TroubleshootingTopic.ClientIsolation -> Icons.Rounded.Router
        TroubleshootingTopic.Vpn -> Icons.Rounded.VpnLock
        is TroubleshootingTopic.FindIpAddress -> Icons.Rounded.Numbers
        TroubleshootingTopic.PairAgain -> Icons.Rounded.Sync
    }

/** A stable name for tests (`troubleshooting.item.<identifier>`), the same as on iOS. */
internal val TroubleshootingTopic.identifier: String
    get() = when (this) {
        TroubleshootingTopic.LocalNetworkPermission -> "localNetwork"
        TroubleshootingTopic.SameNetwork -> "sameNetwork"
        is TroubleshootingTopic.TvPower -> "tvPower"
        is TroubleshootingTopic.RestartTv -> "restartTV"
        is TroubleshootingTopic.TvSettings -> "tvSettings"
        TroubleshootingTopic.ClientIsolation -> "clientIsolation"
        TroubleshootingTopic.Vpn -> "vpn"
        is TroubleshootingTopic.FindIpAddress -> "findIP"
        TroubleshootingTopic.PairAgain -> "pairAgain"
    }

/**
 * The heading over this brand's instructions while the TV's brand is not known. Brand names appear
 * only as plain text.
 */
internal val TVBrandFamily.heading: Int
    get() = when (this) {
        TVBrandFamily.Samsung -> R.string.troubleshooting_brand_samsung
        TVBrandFamily.Lg -> R.string.troubleshooting_brand_lg
        TVBrandFamily.Roku -> R.string.troubleshooting_brand_roku
        TVBrandFamily.AndroidTv -> R.string.troubleshooting_brand_android_tv
        TVBrandFamily.Other -> R.string.troubleshooting_brand_other
    }

/** How to keep the TV reachable in standby, or to turn it on. */
internal val TVBrandFamily.powerInstruction: Int
    get() = when (this) {
        TVBrandFamily.Samsung -> R.string.troubleshooting_power_samsung
        TVBrandFamily.Lg -> R.string.troubleshooting_power_lg
        TVBrandFamily.Roku -> R.string.troubleshooting_power_roku
        TVBrandFamily.AndroidTv -> R.string.troubleshooting_power_android_tv
        TVBrandFamily.Other -> R.string.troubleshooting_power_other
    }

/**
 * How to restart the TV: the maker's own way where it names one (`docs/protocols/<brand>.md` links the
 * pages), else the power plug. LG asks for at least one minute without power.
 */
internal val TVBrandFamily.restartInstruction: Int
    get() = when (this) {
        TVBrandFamily.Samsung -> R.string.troubleshooting_restart_tv_samsung
        TVBrandFamily.Roku -> R.string.troubleshooting_restart_tv_roku
        TVBrandFamily.AndroidTv -> R.string.troubleshooting_restart_tv_android_tv
        TVBrandFamily.Lg, TVBrandFamily.Other -> R.string.troubleshooting_restart_tv_unplug
    }

/** The TV settings that allow control from phone apps. */
internal val TVBrandFamily.settingsInstructions: List<TroubleshootingInstruction>
    get() = when (this) {
        TVBrandFamily.Samsung -> listOf(
            TroubleshootingInstruction.Paragraph(R.string.troubleshooting_tv_settings_samsung),
            TroubleshootingInstruction.Paragraph(R.string.troubleshooting_tv_settings_samsung_access_notification),
        )
        TVBrandFamily.Lg -> listOf(TroubleshootingInstruction.Paragraph(R.string.troubleshooting_tv_settings_lg))
        TVBrandFamily.Roku -> listOf(TroubleshootingInstruction.RokuGuide)
        TVBrandFamily.AndroidTv -> listOf(
            TroubleshootingInstruction.Paragraph(R.string.troubleshooting_tv_settings_android_tv_service),
            TroubleshootingInstruction.Paragraph(R.string.troubleshooting_tv_settings_android_tv_storage),
        )
        TVBrandFamily.Other -> listOf(TroubleshootingInstruction.Paragraph(R.string.troubleshooting_tv_settings_other))
    }

/** Where the TV shows its IP address. */
internal val TVBrandFamily.findIpInstruction: Int
    get() = when (this) {
        TVBrandFamily.Samsung -> R.string.troubleshooting_find_ip_samsung
        TVBrandFamily.Lg -> R.string.troubleshooting_find_ip_lg
        TVBrandFamily.Roku -> R.string.troubleshooting_find_ip_roku
        TVBrandFamily.AndroidTv -> R.string.troubleshooting_find_ip_android_tv
        TVBrandFamily.Other -> R.string.troubleshooting_find_ip_other
    }
