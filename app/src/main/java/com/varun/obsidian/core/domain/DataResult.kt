package com.varun.obsidian.core.domain

/**
 * Typed outcomes for data operations (search, playlist import, stream resolution).
 *
 * Replaces the previous convention of mapping every failure to `emptyList()`/`null`,
 * which made "no results", "no network", "rate limited", and "parse failure"
 * indistinguishable to the UI and unrecoverable for the user.
 *
 * [value] carries the successful payload; failure variants carry a short,
 * user-presentable reason — never a raw stack trace.
 */
sealed class DataResult<out T> {

    /** Full success with a non-empty payload. */
    data class Success<T : Any>(val value: T) : DataResult<T>()

    /** The operation worked but produced nothing (e.g. a genuinely empty playlist). */
    data class Empty(val reason: String? = null) : DataResult<Nothing>()

    /**
     * Some entries were processed before a failure. [value] holds everything that
     * WAS successfully parsed — a malformed playlist entry never destroys a whole import.
     */
    data class PartialSuccess<T : Any>(val value: T, val failedCount: Int, val reason: String) : DataResult<T>()

    /** Caller provided something unusable (blank query, malformed playlist URL, …). */
    data class InvalidInput(val reason: String) : DataResult<Nothing>()

    /** The remote service demanded authentication we do not have. */
    data class AuthenticationRequired(val reason: String = "Authentication required") : DataResult<Nothing>()

    /** Transport-level failure: offline, DNS, TLS, HTTP 5xx. */
    data class NetworkError(val reason: String = "Network unavailable", val cause: Throwable? = null) : DataResult<Nothing>()

    /** The response arrived but could not be understood. */
    data class ParseError(val reason: String = "Could not read the response", val cause: Throwable? = null) : DataResult<Nothing>()

    /** Remote explicitly throttled us (HTTP 429). Respect and surface, never hammer. */
    data class RateLimited(val reason: String = "Too many requests, try again shortly") : DataResult<Nothing>()

    /** Bounded timeout elapsed. */
    data class Timeout(val reason: String = "Request timed out") : DataResult<Nothing>()

    /** Non-network HTTP failure (403/404/…). */
    data class HttpError(val code: Int, val reason: String = "Request failed ($code)") : DataResult<Nothing>()

    /** Anything unexpected. */
    data class UnknownError(val reason: String = "Something went wrong", val cause: Throwable? = null) : DataResult<Nothing>()

    val isRecoverableSuccess: Boolean
        get() = this is Success || this is PartialSuccess

    /** Short, user-presentable message for failure states. */
    val userMessage: String?
        get() = when (this) {
            is Success -> null
            is Empty -> reason ?: "Nothing found"
            is PartialSuccess -> reason
            is InvalidInput -> reason
            is AuthenticationRequired -> reason
            is NetworkError -> reason
            is ParseError -> reason
            is RateLimited -> reason
            is Timeout -> reason
            is HttpError -> reason
            is UnknownError -> reason
        }

    companion object {
        /** Maps a thrown exception to a typed outcome. Cancellation is rethrown, never swallowed. */
        fun <T : Any> fromException(e: Exception): DataResult<T> {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return when {
                e is java.net.UnknownHostException || e is java.net.ConnectException ->
                    NetworkError(cause = e)
                e is java.net.SocketTimeoutException -> Timeout()
                e is java.io.IOException -> NetworkError(reason = "Network error", cause = e)
                e is org.json.JSONException || e is com.google.gson.JsonParseException ->
                    ParseError(cause = e)
                else -> UnknownError(cause = e)
            }
        }
    }
}
