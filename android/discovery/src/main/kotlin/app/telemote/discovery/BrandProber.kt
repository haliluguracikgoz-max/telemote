// Ported from ios/Packages/Discovery/Sources/Discovery/Probe/BrandProber.swift.
package app.telemote.discovery

import app.telemote.transport.HttpClient
import app.telemote.transport.HttpRequest
import app.telemote.transport.HttpResponse
import app.telemote.transport.ServerTrust
import app.telemote.transport.StreamConnecting
import app.telemote.transport.StreamRequest
import app.telemote.transport.TransportError
import app.telemote.transport.WebSocketConnecting
import java.net.URI
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * Probes the brand endpoints on one host, all brands at once, each within a deadline (spec §5 and
 * the brand files in docs/protocols):
 * - Samsung: `GET http://<ip>:8001/api/v2/`, or `https://<ip>:8002/api/v2/` when 8001 refuses
 *   (samsung.md §2).
 * - Roku: `GET http://<ip>:8060/query/device-info`.
 * - LG: `hello` over `wss://<ip>:3001/` (trust on first use, nothing pinned), or `ws://<ip>:3000/`
 *   when 3001 refuses; then an optional `getSystemInfo` for the model.
 * - Android TV: a TCP connection to the remote port 6466.
 */
internal class BrandProber(
    private val http: HttpClient,
    private val webSockets: WebSocketConnecting,
    private val streams: StreamConnecting,
    private val ports: ProbePorts = ProbePorts.STANDARD,
) {
    data class Report(
        val candidates: List<DeviceCandidate> = emptyList(),
        /** The brands whose endpoint answered (even with an error or a refused connection). */
        val respondedBrands: Set<ProbeBrand> = emptySet(),
    ) {
        /** True when anything answered: the host exists. */
        val hostResponded: Boolean get() = respondedBrands.isNotEmpty()
    }

    suspend fun probe(host: String, brands: Set<ProbeBrand>, timeout: Duration): Report = coroutineScope {
        val outcomes = brands.map { brand -> brand to async { probe(brand, host, timeout) } }
        val candidates = ArrayList<DeviceCandidate>()
        val responded = LinkedHashSet<ProbeBrand>()
        for ((brand, pending) in outcomes) {
            val outcome = pending.await()
            outcome.candidate?.let(candidates::add)
            if (outcome.responded) responded.add(brand)
        }
        Report(candidates, responded)
    }

    /** The UPnP description at an SSDP LOCATION. */
    suspend fun description(location: URI, timeout: Duration): DeviceDescription? {
        val result = fetch(location, timeout, limit = DeviceDescription.MAXIMUM_BYTES)
        if (result !is FetchResult.Response || result.response.status != 200) return null
        return DeviceDescription.parse(result.response.body.toByteArray())
    }

    private suspend fun probe(brand: ProbeBrand, host: String, timeout: Duration): BrandOutcome = when (brand) {
        ProbeBrand.Samsung -> probeSamsung(host, timeout)
        ProbeBrand.Roku -> probeRoku(host, timeout)
        ProbeBrand.Lg -> probeLg(host, timeout)
        ProbeBrand.AndroidTv -> probeAndroidTv(host, timeout)
    }

    // region Samsung

    private suspend fun probeSamsung(host: String, timeout: Duration): BrandOutcome {
        val plainUrl = UrlBuilder.url("http", host, ports.samsungHttp, "/api/v2/")
        return when (val result = fetch(plainUrl, timeout)) {
            is FetchResult.Response -> samsungOutcome(result.response, host)
            FetchResult.Refused -> {
                // A closed 8001 is cheap to tell (the host refuses at once): try the TLS port, where
                // the same info answers (samsung.md §2, §3).
                val secureUrl = UrlBuilder.url("https", host, ports.samsungHttps, "/api/v2/")
                val trust = ServerTrust.TrustOnFirstUse(pinnedSha256 = null)
                val secure = fetch(secureUrl, timeout, trust)
                if (secure is FetchResult.Response) samsungOutcome(secure.response, host) else BrandOutcome(null, true)
            }
            FetchResult.Failed -> BrandOutcome(null, false)
        }
    }

    private fun samsungOutcome(response: HttpResponse, host: String): BrandOutcome {
        if (response.status != 200) return BrandOutcome(null, true)
        val info = SamsungDeviceInfo.parse(response.body.toByteArray()) ?: return BrandOutcome(null, true)
        return BrandOutcome(CandidateFactory.samsung(info, host), true)
    }

    // endregion

    // region Roku

    private suspend fun probeRoku(host: String, timeout: Duration): BrandOutcome {
        val url = UrlBuilder.url("http", host, ROKU_PORT, "/query/device-info")
        return when (val result = fetch(url, timeout)) {
            is FetchResult.Response -> BrandOutcome(rokuCandidate(result.response, host), true)
            FetchResult.Refused -> BrandOutcome(null, true)
            FetchResult.Failed -> BrandOutcome(null, false)
        }
    }

    // endregion

    // region LG

    private suspend fun probeLg(host: String, timeout: Duration): BrandOutcome {
        val secure = LgProbe(
            url = UrlBuilder.url("wss", host, LG_SECURE_PORT, "/"),
            trust = ServerTrust.TrustOnFirstUse(pinnedSha256 = null),
            host = host,
            timeout = timeout,
        )
        val first = secure.run(webSockets)
        if (first != LgProbe.Attempt.Refused) return first.outcome
        val plain = LgProbe(
            url = UrlBuilder.url("ws", host, LG_PLAIN_PORT, "/"),
            trust = ServerTrust.System,
            host = host,
            timeout = timeout,
        )
        return plain.run(webSockets).outcome
    }

    // endregion

    // region Android TV

    private suspend fun probeAndroidTv(host: String, timeout: Duration): BrandOutcome {
        val request = StreamRequest(host = host, port = ANDROID_TV_PORT, connectTimeout = timeout)
        val result = withDeadline(timeout + DEADLINE_GRACE) {
            try {
                val connection = streams.connect(request)
                withContext(NonCancellable) { connection.close() }
                ConnectionResult.Open
            } catch (error: TransportError.ConnectionRefused) {
                ConnectionResult.Refused
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ConnectionResult.Failed
            }
        }
        return when (result) {
            ConnectionResult.Open -> BrandOutcome(
                CandidateFactory.androidTv(host, name = null, bluetoothMac = null, source = DiscoverySource.UnicastProbe),
                true,
            )
            ConnectionResult.Refused -> BrandOutcome(null, true)
            ConnectionResult.Failed, null -> BrandOutcome(null, false)
        }
    }

    // endregion

    // region HTTP

    private suspend fun fetch(
        url: URI?,
        timeout: Duration,
        trust: ServerTrust = ServerTrust.System,
        limit: Int = MAXIMUM_ANSWER_BYTES,
    ): FetchResult {
        if (url == null) return FetchResult.Failed
        val request = HttpRequest(url = url, timeout = timeout, trust = trust, maximumResponseBytes = limit)
        return withDeadline(timeout + DEADLINE_GRACE) {
            try {
                FetchResult.Response(http.send(request))
            } catch (error: TransportError.ConnectionRefused) {
                FetchResult.Refused
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                FetchResult.Failed
            }
        } ?: FetchResult.Failed
    }

    // endregion

    private sealed interface FetchResult {
        data class Response(val response: HttpResponse) : FetchResult

        data object Refused : FetchResult

        data object Failed : FetchResult
    }

    private enum class ConnectionResult { Open, Refused, Failed }

    companion object {
        const val ROKU_PORT = 8060
        const val LG_SECURE_PORT = 3001
        const val LG_PLAIN_PORT = 3000
        const val ANDROID_TV_PORT = 6466

        /** The largest brand answer read (device-info, `/api/v2/`). */
        const val MAXIMUM_ANSWER_BYTES = 65_536

        /** How long past its own timeout a request may take before the probe gives up on it. */
        private val DEADLINE_GRACE = 200.milliseconds

        /**
         * 200 with device-info: a Roku with details. 401 from a Roku server: "Control by mobile
         * apps" is disabled. 403 from a Roku server: a Roku that refused the request.
         */
        fun rokuCandidate(response: HttpResponse, host: String): DeviceCandidate? {
            val isRokuServer = response.headers["server"]?.lowercase()?.contains("roku") == true
            return when (response.status) {
                200 -> RokuDeviceInfo.parse(response.body.toByteArray())?.let { CandidateFactory.roku(it, host) }
                    ?: if (isRokuServer) CandidateFactory.roku(host, support = null) else null
                401 -> if (isRokuServer) {
                    CandidateFactory.roku(host, support = TVSupport.NeedsSettingChange(SettingChange.RokuMobileControl))
                } else {
                    null
                }
                403 -> if (isRokuServer) CandidateFactory.roku(host, support = null) else null
                else -> null
            }
        }
    }
}

/** The brand ports probes use: always the standard ones in the app; tests point them at mock TVs. */
data class ProbePorts(val samsungHttp: Int = 8001, val samsungHttps: Int = 8002) {
    companion object {
        val STANDARD = ProbePorts()
    }
}

/** What one brand probe learned. */
internal data class BrandOutcome(val candidate: DeviceCandidate?, val responded: Boolean)
