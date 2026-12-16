package app.telemote.backend

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** An HTTP answer, its body read in full (up to the size limit). */
internal class HttpResult(val status: Int, val headers: Headers, val body: ByteArray) {
    val isSuccess: Boolean
        get() = status in 200..299

    /** A response header by name (any letter case). */
    fun header(name: String): String? = headers[name]
}

internal enum class HttpMethod { Get, Post, Delete }

/**
 * Sends the backend's requests over OkHttp with the system's trust store, and maps failures to
 * [BackendError]s. Request and response bodies are never logged.
 */
internal class BackendHttp(private val client: OkHttpClient, private val configuration: BackendConfiguration) {
    /** Null when the configured base URL is not acceptable: every request then fails with [BackendError.InvalidConfiguration]. */
    private val baseUrl: HttpUrl? = configuration.baseUrl
        .takeIf(BackendConfiguration::isAcceptableBaseUrl)
        ?.trim()
        ?.toHttpUrlOrNull()

    suspend fun send(
        method: HttpMethod,
        path: String,
        query: List<Pair<String, String>> = emptyList(),
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        accessToken: String? = null,
        timeout: Duration? = null,
    ): HttpResult {
        val builder = Request.Builder()
            .url(endpoint(path, query))
            .header("Accept", "application/json")
        if (accessToken != null) {
            builder.header("Authorization", "Bearer $accessToken")
        }
        for ((name, value) in headers) {
            builder.header(name, value)
        }
        val requestBody = body?.toRequestBody(jsonType)
        when (method) {
            HttpMethod.Get -> builder.get()
            HttpMethod.Post -> builder.post(requestBody ?: ByteArray(0).toRequestBody(null))
            HttpMethod.Delete -> builder.delete(requestBody)
        }
        val call = client.newCall(builder.build())
        call.timeout().timeout((timeout ?: configuration.requestTimeout).inWholeMilliseconds, TimeUnit.MILLISECONDS)
        return try {
            call.await()
        } catch (error: ResponseTooLargeException) {
            throw BackendException(BackendError.InvalidResponse, error)
        } catch (error: InterruptedIOException) {
            // The request timed out (OkHttp cancels the call when its timeout fires).
            throw BackendException(BackendError.Offline, error)
        } catch (error: IOException) {
            // A cancelled coroutine gets its CancellationException from `await`, not this: the call
            // was cancelled underneath it (OkHttp's dispatcher), so it may pass when sent again.
            val kind = if (call.isCanceled()) BackendError.Cancelled else BackendError.Offline
            throw BackendException(kind, error)
        }
    }

    /** [path] after the base URL's own path (its trailing slashes dropped), with [query]. */
    private fun endpoint(path: String, query: List<Pair<String, String>>): HttpUrl {
        val base = baseUrl ?: throw BackendException(BackendError.InvalidConfiguration)
        val builder = base.newBuilder()
            .encodedPath(base.encodedPath.trimEnd('/') + path)
            .query(null)
            .fragment(null)
        for ((name, value) in query) {
            builder.addQueryParameter(name, value)
        }
        return builder.build()
    }

    private suspend fun Call.await(): HttpResult = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use { it.toResult() }
                    } catch (error: IOException) {
                        continuation.resumeWithException(error)
                        return
                    }
                    continuation.resume(result)
                }
            },
        )
    }

    private fun Response.toResult(): HttpResult {
        val source = body.source()
        if (source.request(MAXIMUM_RESPONSE_BYTES + 1L)) throw ResponseTooLargeException()
        return HttpResult(code, headers, source.readByteArray())
    }

    private class ResponseTooLargeException : IOException("The response is over the size limit")

    companion object {
        /** Larger responses are rejected (defensive parsing). */
        const val MAXIMUM_RESPONSE_BYTES = 256 * 1024

        private val jsonType = "application/json".toMediaType()

        /** The client the app uses: OkHttp's defaults (system trust), no cache. */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder().build()

        /** The typed error for a failed response, chosen by the error `code`, then by the status. */
        fun error(response: HttpResult): BackendError {
            val envelope = Wire.errorEnvelope(response.body)
            when (envelope?.code.orEmpty()) {
                "invalid_email" -> return BackendError.InvalidEmail
                "invalid_code" -> return BackendError.InvalidCode(envelope?.attemptsRemaining)
                "code_expired" -> return BackendError.CodeExpired
                "too_many_attempts" -> return BackendError.TooManyAttempts
                "email_unavailable" -> return BackendError.EmailUnavailable
                "rate_limited" -> return BackendError.RateLimited(retryAfterSeconds(envelope, response))
                "invalid_refresh_token", "unauthorized" -> return BackendError.SessionExpired
            }
            return when (response.status) {
                401 -> BackendError.SessionExpired
                410 -> BackendError.CodeExpired
                413 -> BackendError.PayloadTooLarge
                429 -> BackendError.RateLimited(retryAfterSeconds(envelope, response))
                else -> BackendError.Server(response.status)
            }
        }

        /** `details.retryAfterSeconds`, else the `Retry-After` header (seconds), else 60; at most a day. */
        fun retryAfterSeconds(envelope: Wire.ErrorEnvelope?, response: HttpResult): Int {
            envelope?.retryAfterSeconds?.takeIf { it >= 1 }?.let { return minOf(it, 86_400) }
            val header = response.header("Retry-After")?.trim { it == ' ' || it == '\t' }?.toIntOrNull()
            header?.takeIf { it >= 1 }?.let { return minOf(it, 86_400) }
            return 60
        }
    }
}
