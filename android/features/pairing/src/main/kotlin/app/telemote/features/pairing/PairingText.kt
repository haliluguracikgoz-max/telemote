package app.telemote.features.pairing

import app.telemote.l10n.R

// The pairing screen's words: brand-aware instructions, one title and body per failure, and the
// action buttons. Brands appear only through the instructions they need, never by name or logo.

/** The "accept on the TV" step's title: Samsung's prompt says Allow; LG and others say Accept. */
internal val TVBrandFamily.acceptTitle: Int
    get() = when (this) {
        TVBrandFamily.Samsung -> R.string.pairing_accept_allow_title
        TVBrandFamily.Lg, TVBrandFamily.Roku, TVBrandFamily.AndroidTv, TVBrandFamily.Other ->
            R.string.pairing_accept_accept_title
    }

/** What the user does on the TV while its prompt is shown. */
internal val TVBrandFamily.acceptBody: Int
    get() = when (this) {
        TVBrandFamily.Samsung -> R.string.pairing_accept_allow_body
        TVBrandFamily.Lg -> R.string.pairing_accept_accept_body
        TVBrandFamily.Roku, TVBrandFamily.AndroidTv, TVBrandFamily.Other -> R.string.pairing_accept_generic_body
    }

/**
 * The failure's title. Samsung reports a Deny made now or earlier as "unauthorized"
 * (`ms.channel.unauthorized`), so on Samsung both read as a declined request.
 */
internal fun PairingFailure.title(brand: TVBrandFamily): Int =
    when (reason) {
        PairingFailure.Reason.Unreachable -> R.string.pairing_failure_unreachable_title
        PairingFailure.Reason.ConnectionRefused -> R.string.pairing_failure_connection_refused_title
        PairingFailure.Reason.TimedOut -> R.string.pairing_failure_timed_out_title
        PairingFailure.Reason.PairingRequired -> R.string.pairing_failure_pairing_required_title
        PairingFailure.Reason.Rejected -> R.string.pairing_failure_rejected_title
        PairingFailure.Reason.PromptExpired -> R.string.pairing_failure_prompt_expired_title
        PairingFailure.Reason.WrongCode -> R.string.pairing_failure_wrong_code_title
        PairingFailure.Reason.Unauthorized ->
            if (brand == TVBrandFamily.Samsung) {
                R.string.pairing_failure_rejected_title
            } else {
                R.string.pairing_failure_unauthorized_title
            }
        PairingFailure.Reason.Unsupported -> R.string.pairing_failure_unsupported_title
        PairingFailure.Reason.LimitedMode -> R.string.pairing_failure_limited_mode_title
        PairingFailure.Reason.CertificateChanged -> R.string.pairing_failure_certificate_changed_title
        PairingFailure.Reason.UntrustedHost -> R.string.pairing_failure_untrusted_host_title
        PairingFailure.Reason.UnexpectedReply -> R.string.pairing_failure_unexpected_reply_title
        PairingFailure.Reason.DisabledRemotely -> R.string.pairing_failure_disabled_remotely_title
        PairingFailure.Reason.Unknown -> R.string.pairing_failure_unknown_title
    }

/**
 * The failure's explanation and next step. A Samsung TV remembers a Deny, so its text leads the
 * user to the TV's device list.
 */
internal fun PairingFailure.message(brand: TVBrandFamily): Int =
    when (reason) {
        PairingFailure.Reason.Unreachable -> R.string.pairing_failure_unreachable_body
        PairingFailure.Reason.ConnectionRefused -> R.string.pairing_failure_connection_refused_body
        PairingFailure.Reason.TimedOut -> R.string.pairing_failure_timed_out_body
        PairingFailure.Reason.PairingRequired -> R.string.pairing_failure_pairing_required_body
        PairingFailure.Reason.Rejected ->
            if (brand == TVBrandFamily.Samsung) {
                R.string.pairing_failure_rejected_body_device_list
            } else {
                R.string.pairing_failure_rejected_body
            }
        PairingFailure.Reason.PromptExpired -> R.string.pairing_failure_prompt_expired_body
        PairingFailure.Reason.WrongCode -> R.string.pairing_failure_wrong_code_body
        PairingFailure.Reason.Unauthorized ->
            if (brand == TVBrandFamily.Samsung) {
                R.string.pairing_failure_rejected_body_device_list
            } else {
                R.string.pairing_failure_unauthorized_body
            }
        PairingFailure.Reason.Unsupported -> R.string.pairing_failure_unsupported_body
        PairingFailure.Reason.LimitedMode -> R.string.pairing_failure_limited_mode_body
        PairingFailure.Reason.CertificateChanged -> R.string.pairing_failure_certificate_changed_body
        PairingFailure.Reason.UntrustedHost -> R.string.pairing_failure_untrusted_host_body
        PairingFailure.Reason.UnexpectedReply -> R.string.pairing_failure_unexpected_reply_body
        PairingFailure.Reason.DisabledRemotely -> R.string.pairing_failure_disabled_remotely_body
        PairingFailure.Reason.Unknown -> R.string.pairing_failure_unknown_body
    }

/** The button title. After Roku Limited mode, "Try again" tests the TV setting again. */
internal fun PairingAction.title(retestsOnForeground: Boolean): Int =
    when (this) {
        PairingAction.TryAgain ->
            if (retestsOnForeground) R.string.pairing_action_test_again else R.string.pairing_action_try_again
        PairingAction.PairAgain -> R.string.pairing_action_pair_again
        PairingAction.Troubleshoot -> R.string.pairing_action_get_help
        PairingAction.Close -> R.string.pairing_action_close
    }

/** A stable name for tests (`pairing.action.<identifier>`), the same as on iOS. */
internal val PairingAction.identifier: String
    get() = when (this) {
        PairingAction.TryAgain -> "tryAgain"
        PairingAction.PairAgain -> "pairAgain"
        PairingAction.Troubleshoot -> "troubleshoot"
        PairingAction.Close -> "close"
    }
