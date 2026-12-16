package app.telemote.features.pairing

import app.telemote.core.TVProtocol

/**
 * The brand families that get their own pairing and troubleshooting instructions. The UI names a
 * brand only as plain text where the user must tell brands apart (never as a logo).
 */
enum class TVBrandFamily {
    Samsung,
    Lg,
    Roku,

    /** Android TV and Google TV sets and streamers (Remote protocol v2). */
    AndroidTv,

    /** Every other protocol, and the Demo TV: generic instructions. */
    Other,
    ;

    companion object {
        fun of(tvProtocol: TVProtocol): TVBrandFamily = when (tvProtocol) {
            TVProtocol.SamsungTizen -> Samsung
            TVProtocol.LgWebOs -> Lg
            TVProtocol.RokuEcp -> Roku
            TVProtocol.AndroidTvRemote -> AndroidTv
            TVProtocol.FireTv, TVProtocol.VizioSmartCast, TVProtocol.SonyBravia, TVProtocol.PhilipsJointSpace,
            TVProtocol.Dlna, TVProtocol.Demo,
            -> Other
        }

        /**
         * The families with dedicated instructions, in the order the UI lists them when the brand is
         * not known yet (for example when discovery found no TV).
         */
        val dedicated: List<TVBrandFamily> = listOf(Samsung, Lg, Roku, AndroidTv)
    }
}
