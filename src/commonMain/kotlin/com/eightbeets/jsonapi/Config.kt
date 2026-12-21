package com.eightbeets.jsonapi

import dev.drewhamilton.poko.Poko
import io.ktor.client.engine.HttpClientEngine
import kotlin.time.Duration

/**
 * Settings for a [JsonApiClient]. Every setting has a default, so set only what you need:
 *
 * ```
 * JsonApiClient("https://example.org/api") {
 *     auth = BearerAuth { tokens.current() }
 *     cache { entries = 50 }
 *     timeouts { request = 30.seconds }
 * }
 * ```
 */
@JsonApiDsl
public class JsonApiConfig internal constructor() {
    /** The credential for every request, or null for a public API. */
    public var auth: Auth? = null

    /** The `Accept-Language` value, or null to omit the header. */
    public var language: String? = null

    /** The Ktor engine, which the caller must close. Null uses the engine on the classpath. */
    public var engine: HttpClientEngine? = null

    /** The extensions and profiles to advertise. */
    public var negotiation: Negotiation = Negotiation()

    /** The checks for documents and writes, or null to tolerate incomplete documents. */
    public var validation: Validation? = null

    /**
     * Accept an `http` base URL. Credentials are then sent unencrypted, so use it only for local development.
     */
    public var allowCleartext: Boolean = false

    /** The `User-Agent` header, or null for the engine's default. Browsers ignore it. */
    public var userAgent: String? = null

    /** Called after every HTTP exchange, or null for no logging. */
    public var logger: RequestLogger? = null

    /** How often a failed GET is retried on network errors and 502 to 504 responses. Writes are never retried. */
    public var retries: Int = 2
        set(value) {
            require(value >= 0) { "Retries cannot be negative" }
            field = value
        }

    /** ETag revalidation. Off by default. */
    public val cache: CacheConfig = CacheConfig()

    /** Request timeouts. None by default, so the engine's own limits apply. */
    public val timeouts: TimeoutConfig = TimeoutConfig()

    /** Configure [cache]. */
    public fun cache(build: CacheConfig.() -> Unit): Unit = cache.build()

    /** Configure [timeouts]. */
    public fun timeouts(build: TimeoutConfig.() -> Unit): Unit = timeouts.build()
}

private const val DEFAULT_CACHE_BYTES = 1024 * 1024

/** Keeps responses for ETag revalidation. Entries always require revalidation with the server. */
@JsonApiDsl
public class CacheConfig internal constructor() {
    /** The most responses to keep. Zero disables the cache. */
    public var entries: Int = 0
        set(value) {
            require(value >= 0) { "Cache entries cannot be negative" }
            field = value
        }

    /** The most response body bytes to keep. One MiB by default. */
    public var bytes: Int = DEFAULT_CACHE_BYTES
        set(value) {
            require(value > 0) { "Cache bytes must be positive" }
            field = value
        }
}

/** Ktor's `HttpTimeout` limits. Null leaves a limit to the engine. */
@JsonApiDsl
public class TimeoutConfig internal constructor() {
    /** The whole exchange, from sending the request to reading the last byte. */
    public var request: Duration? = null

    /** Opening the connection. */
    public var connect: Duration? = null

    /** The longest pause between two packets. */
    public var socket: Duration? = null

    internal val isSet: Boolean get() = request != null || connect != null || socket != null
}

/** Receives one [RequestEvent] per HTTP exchange, including retries. Headers and bodies are never passed. */
public fun interface RequestLogger {
    /** Record [event]. Keep it quick, because the request waits for it. */
    public fun log(event: RequestEvent)
}

/**
 * One HTTP exchange.
 *
 * @property method the HTTP method
 * @property url the full URL, including query parameters such as cursors
 * @property status the HTTP status, or null if no response arrived
 * @property duration the time from sending the request to receiving the response headers
 * @property error the failure, if no response arrived
 */
@Poko
public class RequestEvent internal constructor(
    public val method: String,
    public val url: String,
    public val status: Int?,
    public val duration: Duration,
    public val error: Throwable?,
)
