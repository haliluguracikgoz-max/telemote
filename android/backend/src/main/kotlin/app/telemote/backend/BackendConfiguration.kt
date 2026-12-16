package app.telemote.backend

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Where the backend lives and who is calling it.
 *
 * @property baseUrl `https://<host>`; endpoint paths are appended to it (a path in it is kept).
 * @property appVersion the app's version name (`0.1.0`), sent with the session (support) and the
 *   config request.
 * @property build the app's version code.
 * @property platform `android`.
 * @property requestTimeout the timeout of one request.
 */
data class BackendConfiguration(
    val baseUrl: String,
    val appVersion: String,
    val build: String,
    val platform: String = "android",
    val requestTimeout: Duration = 15.seconds,
) {
    companion object {
        /** Hosts a plain-HTTP base URL may name: the local machine only. */
        private val localHosts = setOf("localhost", "127.0.0.1", "::1", "[::1]")

        /**
         * The configuration for this build, from its build config: the API base URL, the version
         * name and the version code. Null when the base URL is missing or not acceptable (see
         * [isAcceptableBaseUrl]).
         */
        fun fromBuild(baseUrl: String?, appVersion: String?, build: String?): BackendConfiguration? {
            val text = baseUrl?.trim() ?: return null
            if (!isAcceptableBaseUrl(text)) return null
            return BackendConfiguration(
                baseUrl = text,
                appVersion = appVersion?.takeIf { it.isNotBlank() } ?: "0",
                build = build?.takeIf { it.isNotBlank() } ?: "0",
            )
        }

        /** HTTPS with a host, or plain HTTP to the local machine (a backend on the developer's computer). */
        fun isAcceptableBaseUrl(text: String): Boolean {
            val trimmed = text.trim()
            // The parser fills in what is missing; the text itself must say what is needed.
            if (trimmed.contains('?') || trimmed.contains('#')) return false
            val url = trimmed.toHttpUrlOrNull() ?: return false
            if (url.host.isEmpty()) return false
            return when (url.scheme) {
                "https" -> true
                "http" -> url.host.lowercase() in localHosts
                else -> false
            }
        }
    }
}
