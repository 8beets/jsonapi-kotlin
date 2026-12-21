package com.eightbeets.jsonapi

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.decodeURLPart
import kotlinx.io.IOException
import kotlin.time.TimeSource

/** A conditional request header and its entity tag. */
internal class Precondition private constructor(val header: String, val tag: String) {
    companion object {
        fun ifMatch(tag: String?): Precondition? = tag?.let { Precondition(HttpHeaders.IfMatch, it) }

        fun ifNoneMatch(tag: String?): Precondition? = tag?.let { Precondition(HttpHeaders.IfNoneMatch, it) }
    }
}

/** Sends requests below [root] with the configured headers, limits, retries and logging. */
internal class Transport(settings: JsonApiConfig, private val root: Url) : AutoCloseable {
    private val negotiation = settings.negotiation
    private val userAgent = settings.userAgent
    private val language = settings.language
    private val http = settings.engine.let { engine ->
        if (engine == null) HttpClient { setUp(settings) } else HttpClient(engine) { setUp(settings) }
    }

    suspend fun send(
        verb: HttpMethod,
        url: Url,
        credential: Auth.Credential?,
        payload: String? = null,
        precondition: Precondition? = null,
    ): HttpResponse {
        url.requireTrustedEndpoint(root)
        return http.request(url) {
            method = verb
            credential?.let { header(it.header, it.value) }
            header(HttpHeaders.Accept, negotiation.accept)
            userAgent?.let { header(HttpHeaders.UserAgent, it) }
            language?.let { header(HttpHeaders.AcceptLanguage, it) }
            precondition?.let { header(it.header, it.tag) }
            if (payload != null) {
                contentType(negotiation.mediaType)
                setBody(payload)
            }
        }
    }

    override fun close() = http.close()
}

/** Reject URLs outside [root] before any credential is added, including encoded traversal and separator tricks. */
internal fun Url.requireTrustedEndpoint(root: Url) {
    require(protocol == root.protocol && host == root.host && port == root.port)
    require(user == null && fragment.isEmpty() && encodedPath.startsWith(root.encodedPath))
    require(
        encodedPath.split('/').none {
            val part = it.decodeURLPart()
            part == "." || part == ".." || part.any { char -> char in "/\\%" }
        },
    )
}

internal fun Url.endpoint(path: String) = Url(toString() + path.trimStart('/'))

private fun HttpClientConfig<*>.setUp(settings: JsonApiConfig) {
    followRedirects = false
    settings.timeouts.takeIf { it.isSet }?.let { limits ->
        install(HttpTimeout) {
            limits.request?.let { requestTimeoutMillis = it.inWholeMilliseconds }
            limits.connect?.let { connectTimeoutMillis = it.inWholeMilliseconds }
            limits.socket?.let { socketTimeoutMillis = it.inWholeMilliseconds }
        }
    }
    if (settings.retries > 0) installRetry(settings.retries)
    settings.logger?.let { install(logging(it)) }
}

private fun logging(logger: RequestLogger) = createClientPlugin("JsonApiRequestLogger") {
    // Installed after HttpRequestRetry, so every attempt is reported.
    on(Send) { request ->
        val start = TimeSource.Monotonic.markNow()
        val method = request.method.value
        val url = request.url.buildString()
        // Report every failure, cancellation included, and rethrow it unchanged.
        runCatching { proceed(request) }
            .onSuccess { logger.log(RequestEvent(method, url, it.response.status.value, start.elapsedNow(), null)) }
            .onFailure { logger.log(RequestEvent(method, url, null, start.elapsedNow(), it)) }
            .getOrThrow()
    }
}

private fun HttpClientConfig<*>.installRetry(times: Int) {
    install(HttpRequestRetry) {
        maxRetries = times
        retryIf { request, response ->
            request.method == HttpMethod.Get &&
                response.status.value in HttpStatusCode.BadGateway.value..HttpStatusCode.GatewayTimeout.value
        }
        retryOnExceptionIf { request, cause ->
            request.method == HttpMethod.Get && cause is IOException
        }
        exponentialDelay()
    }
}
