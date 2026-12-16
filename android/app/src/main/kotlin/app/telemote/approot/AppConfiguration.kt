package app.telemote.approot

import java.net.URI

/**
 * App identity and environment values, from the build (`BuildConfig`, set in `app/build.gradle.kts`).
 * Read once at launch. It holds no secrets: the RevenueCat key is the public SDK key that every copy
 * of the app ships with. A port of the iOS `AppConfiguration`.
 */
data class AppConfiguration(
    /** The Railway backend (`docs/API.md`). Null when the build value is missing or not HTTPS. */
    val apiBaseUrl: URI?,
    val supportEmail: String?,
    val privacyUrl: URI?,
    val termsUrl: URI?,
    /**
     * RevenueCat's public SDK key (`goog_...`). Null when the build has none: purchases are then
     * unavailable and the paywall says so instead of crashing.
     */
    val revenueCatApiKey: String?,
    /** The application id, which is also the Google Play listing's id (`app.telemote`). */
    val applicationId: String,
    /** The name under the launcher icon. */
    val appName: String,
    /** `versionName`, for example "0.1.0". */
    val appVersion: String,
    /** `versionCode`, for example "1". */
    val buildNumber: String,
) {
    /** `mailto:` link to the support address (Settings and the paywall); null when it is not a plain address. */
    val supportMailUri: URI?
        get() {
            val address = supportEmail?.takeIf(::isPlainEmailAddress) ?: return null
            return runCatching { URI("mailto:$address") }.getOrNull()
        }

    /**
     * The app's Google Play listing, where an update installs (the update screen) and where "Rate
     * Telemote" leads: Play In-App Review waits for the owner's approval (ADR 0005 §8), so the app
     * never prompts. Null when the application id cannot be a Play package name.
     */
    val playListingUrl: URI?
        get() = applicationId.takeIf(::isPackageName)
            ?.let { runCatching { URI("https://play.google.com/store/apps/details?id=$it") }.getOrNull() }

    /** The Play Store app's own link to the listing, tried before [playListingUrl]. */
    val playStoreAppUri: URI?
        get() = applicationId.takeIf(::isPackageName)?.let { runCatching { URI("market://details?id=$it") }.getOrNull() }

    companion object {
        /**
         * The configuration from raw build values. Empty values count as missing; URLs must use
         * HTTPS (plain HTTP only for a loopback host, a backend on the developer's machine).
         */
        fun fromBuildValues(
            apiBaseUrl: String,
            supportEmail: String,
            privacyUrl: String,
            termsUrl: String,
            revenueCatApiKey: String,
            applicationId: String,
            appName: String,
            appVersion: String,
            buildNumber: String,
        ): AppConfiguration = AppConfiguration(
            apiBaseUrl = webUrl(apiBaseUrl),
            supportEmail = supportEmail.trim().ifEmpty { null },
            privacyUrl = webUrl(privacyUrl),
            termsUrl = webUrl(termsUrl),
            revenueCatApiKey = revenueCatApiKey.trim().takeIf(::isPlausibleSdkKey),
            applicationId = applicationId,
            appName = appName,
            appVersion = appVersion.trim().ifEmpty { "0" },
            buildNumber = buildNumber.trim().ifEmpty { "0" },
        )

        /**
         * [text] as an absolute HTTPS URL with a host, or HTTP for a loopback host; null otherwise.
         */
        fun webUrl(text: String): URI? {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return null
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val host = uri.host?.takeIf { it.isNotEmpty() } ?: return null
            return when (uri.scheme?.lowercase()) {
                "https" -> uri
                "http" -> uri.takeIf { host.lowercase() in LOOPBACK_HOSTS }
                else -> null
            }
        }

        /**
         * One `@`, a non-empty name, a dotted domain, and only characters that need no escaping in
         * a `mailto:` URI.
         */
        fun isPlainEmailAddress(text: String): Boolean {
            if (text.length > 254 || !text.all { it in EMAIL_CHARACTERS }) return false
            val parts = text.split("@")
            if (parts.size != 2) return false
            val domain = parts[1]
            return parts[0].isNotEmpty() && domain.contains('.') && !domain.startsWith('.') && !domain.endsWith('.')
        }

        /** A Java package name as Google Play requires one: dotted segments of letters, digits and `_`. */
        fun isPackageName(text: String): Boolean = PACKAGE_NAME.matches(text)

        /** RevenueCat SDK keys are short ASCII tokens such as `goog_AbC123`; anything else is not a key. */
        private fun isPlausibleSdkKey(text: String): Boolean = SDK_KEY.matches(text)

        private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "::1", "[::1]")
        private val EMAIL_CHARACTERS: Set<Char> =
            (('a'..'z') + ('A'..'Z') + ('0'..'9') + listOf('.', '-', '_', '+', '@')).toSet()
        private val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        private val SDK_KEY = Regex("[A-Za-z0-9_]{8,128}")
    }
}
