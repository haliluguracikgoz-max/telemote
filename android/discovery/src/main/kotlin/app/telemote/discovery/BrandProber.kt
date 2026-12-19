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
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/**
 * Probes the brand endpoints on one host, all brands at once, each within a deadline (spec §5 and
 * the brand files in docs/protocols), and takes the sweep's first look at a host ([look]):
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
    /** Opens the sweep's connections. */
    private val sweepStreams: StreamConnecting = streams,
    private val ports: ProbePorts = ProbePorts.STANDARD,
) {
    constructor(dependencies: LocalNetworkDiscovery.Dependencies, ports: ProbePorts) :
        this(dependencies.http, dependencies.webSockets, dependencies.streams, dependencies.sweepStreams, ports)

    data class Report(
        val candidates: List<DeviceCandidate> = emptyList(),
        /** The brands whose endpoint answered (even with an error or a refused connection). */
        val respondedBrands: Set<ProbeBrand> = emptySet(),
        /** Those of them that refused every connection: no such TV is there, or it is starting up. */
        val refusedBrands: Set<ProbeBrand> = emptySet(),
        /** The host accepted or refused a connection of the sweep ([look]), whatever came after that. */
        val hasAnsweredLook: Boolean = false,
    ) {
        constructor(brand: ProbeBrand, outcome: BrandOutcome) : this(
            candidates = listOfNotNull(outcome.candidate),
            respondedBrands = if (outcome.responded) setOf(brand) else emptySet(),
            refusedBrands = if (outcome.isRefusal) setOf(brand) else emptySet(),
        )

        /** True when anything answered: the host exists. */
        val hostResponded: Boolean get() = hasAnsweredLook || respondedBrands.isNotEmpty()

        operator fun plus(other: Report): Report = Report(
            candidates = candidates + other.candidates,
            respondedBrands = respondedBrands + other.respondedBrands,
            refusedBrands = refusedBrands + other.refusedBrands,
            hasAnsweredLook = hasAnsweredLook || other.hasAnsweredLook,
        )
    }

    suspend fun probe(host: String, brands: Set<ProbeBrand>, timeout: Duration): Report = coroutineScope {
        brands.map { brand -> async { Report(brand, probe(brand, host, timeout)) } }.awaitAll().fold(Report(), Report::plus)
    }

    /**
     * The sweep's look for [brand] at a host that may not exist: one connection to the brand's first
     * port, for [connectTimeout]. A port that opens gets the brand's probe, with [timeout]. A port that
     * refuses shows that the host exists, so the brand's second port is worth trying too.
     */
    suspend fun look(brand: ProbeBrand, host: String, connectTimeout: Duration, timeout: Duration): Report {
        val outcome = when (connect(sweepStreams, host, firstPort(brand), connectTimeout)) {
            ConnectionResult.Open -> when (brand) {
                ProbeBrand.AndroidTv -> androidTvOutcome(ConnectionResult.Open, host) // its probe asks for no more
                else -> probe(brand, host, timeout)
            }
            ConnectionResult.Refused -> probeSecondPort(brand, host, timeout)
            ConnectionResult.Silent -> return Report()
        }
        return Report(brand, outcome).copy(hasAnsweredLook = true)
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

    /** The port that [brand]'s probe tries first. */
    private fun firstPort(brand: ProbeBrand): Int = when (brand) {
        ProbeBrand.Samsung -> ports.samsungHttp
        ProbeBrand.Roku -> ROKU_PORT
        ProbeBrand.Lg -> LG_SECURE_PORT
        ProbeBrand.AndroidTv -> ANDROID_TV_PORT
    }

    /**
     * What is left to try once [brand]'s first port refused the connection, which shows that the host
     * exists: Samsung's TLS port, where the same info answers (samsung.md §2, §3), and LG's plain
     * WebSocket.
     */
    private suspend fun probeSecondPort(brand: ProbeBrand, host: String, timeout: Duration): BrandOutcome = when (brand) {
        ProbeBrand.Samsung -> probeSecureSamsung(host, timeout)
        ProbeBrand.Lg -> probePlainLg(host, timeout)
        ProbeBrand.Roku, ProbeBrand.AndroidTv -> BrandOutcome.REFUSAL
    }

    // region Samsung

    private suspend fun probeSamsung(host: String, timeout: Duration): BrandOutcome {
        val plainUrl = UrlBuilder.url("http", host, ports.samsungHttp, "/api/v2/")
        return when (val result = fetch(plainUrl, timeout)) {
            is FetchResult.Response -> samsungOutcome(result.response, host)
            FetchResult.Refused -> probeSecondPort(ProbeBrand.Samsung, host, timeout)
            FetchResult.Failed -> BrandOutcome(null, false)
        }
    }

    private suspend fun probeSecureSamsung(host: String, timeout: Duration): BrandOutcome {
        val secureUrl = UrlBuilder.url("https", host, ports.samsungHttps, "/api/v2/")
        val result = fetch(secureUrl, timeout, trust = ServerTrust.TrustOnFirstUse(pinnedSha256 = null))
        return if (result is FetchResult.Response) samsungOutcome(result.response, host) else BrandOutcome.REFUSAL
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
            FetchResult.Refused -> BrandOutcome.REFUSAL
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
        return if (first == LgProbe.Attempt.Refused) probeSecondPort(ProbeBrand.Lg, host, timeout) else first.outcome
    }

    private suspend fun probePlainLg(host: String, timeout: Duration): BrandOutcome {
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

    private suspend fun probeAndroidTv(host: String, timeout: Duration): BrandOutcome =
        androidTvOutcome(connect(streams, host, ANDROID_TV_PORT, timeout), host)

    private fun androidTvOutcome(result: ConnectionResult, host: String): BrandOutcome = when (result) {
        ConnectionResult.Open -> BrandOutcome(
            CandidateFactory.androidTv(host, name = null, bluetoothMac = null, source = DiscoverySource.UnicastProbe),
            true,
        )
        ConnectionResult.Refused -> BrandOutcome.REFUSAL
        ConnectionResult.Silent -> BrandOutcome(null, false)
    }

    // endregion

    // region TCP

    /** Opens a TCP connection and closes it again. */
    private suspend fun connect(streams: StreamConnecting, host: String, port: Int, timeout: Duration): ConnectionResult {
        val request = StreamRequest(host = host, port = port, connectTimeout = timeout)
        return withDeadline(timeout + DEADLINE_GRACE) {
            try {
                val connection = streams.connect(request)
                withContext(NonCancellable) { connection.close() }
                ConnectionResult.Open
            } catch (error: TransportError.ConnectionRefused) {
                ConnectionResult.Refused
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ConnectionResult.Silent
            }
        } ?: ConnectionResult.Silent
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

    /** What became of one TCP connection. */
    private enum class ConnectionResult {
        Open,
        Refused,

        /** Nobody answered in time, or the connection did not get out. */
        Silent,
    }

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
internal data class BrandOutcome(
    val candidate: DeviceCandidate?,
    val responded: Boolean,
    val isRefusal: Boolean = false,
) {
    companion object {
        /**
         * The first port refused the connection, and the second one, where the brand has one, gave no
         * answer either.
         */
        val REFUSAL = BrandOutcome(candidate = null, responded = true, isRefusal = true)
    }
}
