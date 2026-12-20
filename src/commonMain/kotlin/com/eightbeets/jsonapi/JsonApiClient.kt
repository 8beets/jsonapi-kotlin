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
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.request
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.decodeURLPart
import io.ktor.http.isSuccess
import kotlinx.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlin.time.TimeSource

private val relationshipMethods = setOf(HttpMethod.Post, HttpMethod.Patch, HttpMethod.Delete)

private val writeMethods = setOf(HttpMethod.Post, HttpMethod.Patch, HttpMethod.Put, HttpMethod.Delete)

private inline fun <reified T> encodeData(data: T) = json.encodeToString(mapOf("data" to data))

private fun decodeErrors(body: String): ErrorDocument = try {
    json.decodeFromString<ErrorDocument>(body)
} catch (_: SerializationException) {
    ErrorDocument() // A proxy can return HTML instead of a JSON:API error.
}

private fun Url.requireTrustedEndpoint(root: Url) {
    // Check before adding credentials. Reject encoded traversal and separator tricks.
    require(protocol == root.protocol && host == root.host && port == root.port)
    require(user == null && fragment.isEmpty() && encodedPath.startsWith(root.encodedPath))
    require(
        encodedPath.split('/').none {
            val part = it.decodeURLPart()
            part == "." || part == ".." || part.any { char -> char in "/\\%" }
        },
    )
}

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
        try {
            proceed(request).also {
                logger.log(RequestEvent(method, url, it.response.status.value, start.elapsedNow(), null))
            }
        } catch (e: Throwable) {
            logger.log(RequestEvent(method, url, null, start.elapsedNow(), e))
            throw e
        }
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

/**
 * Reads and writes JSON:API documents below one base URL. Use one client per server and signed-in account,
 * and close it when finished.
 *
 * Failed GETs are retried on network errors and 502 to 504 responses. Writes are never retried.
 * Requests and links outside [baseUrl] are rejected before any credential is sent. A response that breaks the
 * specification throws [JsonApiProtocolException].
 *
 * @param baseUrl the HTTPS root that every path is resolved against
 * @param configure the settings. See [JsonApiConfig]
 */
public class JsonApiClient(baseUrl: String, configure: JsonApiConfig.() -> Unit = {}) : AutoCloseable {
    private val settings = JsonApiConfig().apply(configure)
    private val auth = settings.auth
    private val language = settings.language
    private val negotiation = settings.negotiation
    private val validation = settings.validation
    private val userAgent = settings.userAgent

    private val cache = settings.cache.let { if (it.entries == 0) null else RevalidationCache(it.entries, it.bytes) }

    private val root = Url(baseUrl.trimEnd('/') + "/").also {
        require(it.protocol == URLProtocol.HTTPS || (settings.allowCleartext && it.protocol == URLProtocol.HTTP)) {
            "The base URL must use HTTPS"
        }
        require(it.user == null && it.parameters.isEmpty() && it.fragment.isEmpty()) {
            "The base URL cannot contain credentials, a query or a fragment"
        }
    }
    private val http = settings.engine.let { engine ->
        if (engine == null) HttpClient { setUp(settings) } else HttpClient(engine) { setUp(settings) }
    }

    /** Read a document. Throws [ApiException] for an HTTP failure. */
    public suspend fun get(path: String, query: Map<String, String> = emptyMap()): Document =
        requireNotNull(getResult(path, query).documentOrThrow())

    /** Read a document and return HTTP failures as [ApiResult.Failure]. */
    public suspend fun getResult(path: String, query: Map<String, String> = emptyMap()): ApiResult =
        read(address(path, query))

    /**
     * Follow a pagination link with GET, or return null if there is no link.
     *
     * @param link the absolute or relative URL from the server
     * @param relativeTo the path of the request that returned the link. Needed for query-only and
     * path-relative links
     */
    public suspend fun page(link: String?, relativeTo: String = ""): Document? =
        link?.let { fetchPage(resolve(it, relativeTo).toString()) }

    internal suspend fun fetchPage(address: String) = requireNotNull(read(Url(address)).documentOrThrow())

    internal fun resolve(link: String, relativeTo: String): Url {
        val base = if (relativeTo.contains("://")) Url(relativeTo) else root.endpoint(relativeTo)
        base.requireTrustedEndpoint(root)
        val address = base.toString().substringBefore('?')
        require(!link.startsWith("//")) { "Network-path references are not accepted" }
        return when {
            link.startsWith("/") -> Url(root.toString().removeSuffix(root.encodedPath) + link)
            link.startsWith("?") -> Url(address + link)
            link.substringBefore('?').substringBefore('/').contains(':') -> Url(link)
            else -> Url(address.substringBeforeLast('/') + "/" + link)
        }.also { it.requireTrustedEndpoint(root) }
    }

    /** Send a resource. Throws [ApiException] for an HTTP failure and returns null without a response document. */
    public suspend fun write(method: HttpMethod, path: String, resource: Resource? = null): Document? =
        writeResult(method, path, resource).documentOrThrow()

    /** Send a resource and return HTTP failures as [ApiResult.Failure]. */
    public suspend fun writeResult(method: HttpMethod, path: String, resource: Resource? = null): ApiResult =
        writeResult(method, path, resource, null)

    /** Send a resource only if [ifMatch], a strong quoted entity tag, is still current. Null sends it unconditionally. */
    public suspend fun writeResult(method: HttpMethod, path: String, resource: Resource?, ifMatch: String?): ApiResult {
        require(method in writeMethods)
        if (validation != null) {
            if (method == HttpMethod.Patch) requireNotNull(resource)
            resource?.let { validation.checkWrite(it, method == HttpMethod.Patch) }
        }
        val result = request(method, root.endpoint(path), payload = resource?.let { encodeData(it) }, ifMatch = ifMatch)
        if (validation != null && method == HttpMethod.Patch && result is ApiResult.Ok) {
            protocol(result.document.data !is JsonArray) { "PATCH requires a single resource" }
            result.document.resources.singleOrNull()?.let { row ->
                protocol(row.type == resource?.type && row.id == resource.id) { "PATCH response identity mismatch" }
            }
        }
        return result
    }

    /** Send a resource and require exactly one in the response. */
    public suspend fun writeOne(method: HttpMethod, path: String, resource: Resource): Resource =
        requireNotNull(write(method, path, resource)).single()

    /** PATCH the relationship endpoint with one identifier or explicit null to clear it. */
    public suspend fun replaceToOne(path: String, target: ResourceIdentifier?): Document? =
        replaceToOne(path, target, null)

    /** Replace a to-one relationship only if [ifMatch], a strong quoted entity tag, is still current. */
    public suspend fun replaceToOne(path: String, target: ResourceIdentifier?, ifMatch: String?): Document? {
        if (validation != null) target?.let { checkName(it.type) }
        return relationship(HttpMethod.Patch, path, encodeData(target), many = false, ifMatch = ifMatch)
    }

    /** POST adds members, PATCH replaces the set, DELETE removes members. */
    public suspend fun updateToMany(path: String, method: HttpMethod, targets: List<ResourceIdentifier>): Document? =
        updateToMany(path, method, targets, null)

    /** Change a to-many relationship only if [ifMatch], a strong quoted entity tag, is still current. */
    public suspend fun updateToMany(
        path: String,
        method: HttpMethod,
        targets: List<ResourceIdentifier>,
        ifMatch: String?,
    ): Document? {
        require(method in relationshipMethods)
        if (validation != null) checkTargets(targets)
        return relationship(method, path, encodeData(targets), many = true, ifMatch = ifMatch)
    }

    private suspend fun relationship(
        method: HttpMethod,
        path: String,
        payload: String,
        many: Boolean,
        ifMatch: String?,
    ): Document? {
        val result = request(method, root.endpoint(path), payload = payload, ifMatch = ifMatch)
        if (validation != null && result is ApiResult.Ok) {
            protocol((result.document.data is JsonArray) == many) { "Unexpected relationship cardinality" }
        }
        return result.documentOrThrow()
    }

    private fun address(path: String, query: Map<String, String>): Url = URLBuilder(root.endpoint(path)).apply {
        query.forEach { (key, value) -> parameters.append(key, value) }
    }.build()

    /**
     * Read a document unless the saved copy is still current. Bypasses the automatic cache.
     *
     * @param etag the quoted tag saved for this account, URL and representation, or null on the first read
     */
    public suspend fun getIfChanged(
        path: String,
        etag: String? = null,
        query: Map<String, String> = emptyMap(),
    ): Conditional<Document> {
        val url = address(path, query)
        val response = fetch(url, auth?.current(), etag?.checkedTag())
        if (response.status == HttpStatusCode.NotModified) {
            return Conditional.NotModified(response.confirmedTag(etag))
        }
        val document = requireNotNull(decode(HttpMethod.Get, response).documentOrThrow())
        return Conditional.Modified(document, response.headers.entityTag)
    }

    private fun HttpResponse.confirmedTag(sent: String?): String {
        val known = sent ?: throw JsonApiProtocolException("Unsolicited 304 response")
        val tag = fromServer { headers[HttpHeaders.ETag]?.checkedTag() } ?: known
        protocol(tag.removePrefix("W/") == known.removePrefix("W/")) { "Mismatched 304 validator" }
        return tag
    }

    private suspend fun read(url: Url): ApiResult {
        val credential = auth?.current()
        if (cache == null) return decodeRead(fetch(url, credential, null), null).result
        return cache.read(url.toString(), credential?.identity ?: this) { previous ->
            decodeRead(fetch(url, credential, previous?.tag), previous)
        }
    }

    private suspend fun decodeRead(
        response: HttpResponse,
        previous: RevalidationCache.Entry?,
    ): RevalidationCache.Response {
        val headers = response.headers
        if (response.status == HttpStatusCode.NotModified) {
            val tag = response.confirmedTag(previous?.tag)
            val saved = requireNotNull(previous)
            val entry = if (headers.storable()) RevalidationCache.Entry(tag, saved.document, saved.bytes) else null
            return RevalidationCache.Response(ApiResult.Ok(saved.document), entry)
        }
        val tag = headers.entityTag
        if (cache == null || tag == null || !headers.storable()) {
            return RevalidationCache.Response(decode(HttpMethod.Get, response), null)
        }
        val bytes = response.bodyAsBytes()
        val result = decode(HttpMethod.Get, response, bytes)
        val entry = if (result is ApiResult.Ok) RevalidationCache.Entry(tag, result.document, bytes.size) else null
        return RevalidationCache.Response(result, entry)
    }

    private suspend fun fetch(url: Url, credential: Auth.Credential?, tag: String?): HttpResponse {
        val response = send(HttpMethod.Get, url, credential, ifNoneMatch = tag)
        if (credential == null || response.status != HttpStatusCode.Unauthorized) return response
        val next = auth?.renew(credential) ?: return response
        cache?.invalidate()
        // A different credential must never reuse the previous representation.
        return send(HttpMethod.Get, url, next).also {
            protocol(it.status != HttpStatusCode.NotModified) { "304 response to a request without a validator" }
        }
    }

    private suspend fun request(verb: HttpMethod, url: Url, payload: String?, ifMatch: String? = null): ApiResult {
        val response = send(verb, url, auth?.current(), payload, ifMatch?.checkedTag(strong = true))
        if (response.status.isSuccess()) cache?.written(url.toString())
        return decode(verb, response)
    }

    private suspend fun send(
        verb: HttpMethod,
        url: Url,
        credential: Auth.Credential?,
        payload: String? = null,
        ifMatch: String? = null,
        ifNoneMatch: String? = null,
    ): HttpResponse {
        url.requireTrustedEndpoint(root)
        return http.request(url) {
            method = verb
            credential?.let { header(it.header, it.value) }
            header(HttpHeaders.Accept, negotiation.accept)
            userAgent?.let { header(HttpHeaders.UserAgent, it) }
            language?.let { header(HttpHeaders.AcceptLanguage, it) }
            ifMatch?.let { header(HttpHeaders.IfMatch, it) }
            ifNoneMatch?.let { header(HttpHeaders.IfNoneMatch, it) }
            if (payload != null) {
                contentType(negotiation.mediaType)
                setBody(payload)
            }
        }
    }

    private suspend fun decode(verb: HttpMethod, response: HttpResponse, bytes: ByteArray? = null): ApiResult {
        val body = if (response.status ==
            HttpStatusCode.NoContent
        ) {
            ""
        } else {
            bytes?.decodeToString() ?: response.bodyAsText()
        }
        return fromServer { interpret(verb, response, body) }
    }

    private fun interpret(verb: HttpMethod, response: HttpResponse, body: String): ApiResult {
        val status = response.status
        if (validation != null) checkStatus(verb, status)
        if (status == HttpStatusCode.NoContent) return ApiResult.NoContent
        val location = response.headers[HttpHeaders.Location]
        if (status == HttpStatusCode.Accepted && body.isEmpty()) return ApiResult.Accepted(null, location)
        val type = response.contentType()
        if (!status.isSuccess()) {
            val retryAfter = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull()
            val error = if (validation != null &&
                type?.withoutParameters() == negotiation.mediaType.withoutParameters()
            ) {
                negotiation.checkResponse(type)
                validation.decodeFailure(json.parseToJsonElement(body).jsonObject)
            } else {
                decodeErrors(body)
            }
            return ApiResult.Failure(ApiException(status.value, error.errors, retryAfter, error))
        }
        if (validation != null) {
            protocol(type?.withoutParameters() == negotiation.mediaType.withoutParameters()) {
                "Unexpected media type $type"
            }
        }
        negotiation.checkResponse(type)
        val document = decodeDocument(body, validation, type?.parameter("ext") != null)
            .received(response.request.url.toString())
        return when (status) {
            HttpStatusCode.Accepted -> ApiResult.Accepted(document, location)

            HttpStatusCode.Created -> {
                val self = document.resources.singleOrNull()?.links?.get("self")?.href
                if (validation != null && self != null && location != null) {
                    protocol(self == location) { "Location and resource self link disagree" }
                }
                ApiResult.Created(document, location)
            }

            else -> ApiResult.Ok(document)
        }
    }

    /** Cancel shared reads and release the client. An engine passed to the constructor stays open. */
    override fun close() {
        cache?.close()
        http.close()
    }
}

private fun decodeDocument(body: String, validation: Validation?, extended: Boolean): Document {
    if (validation == null && !extended) return json.decodeFromString<Document>(body)
    val root = json.parseToJsonElement(body).jsonObject
    val document = validation?.decodeSuccess(root, extended) ?: json.decodeFromJsonElement<Document>(root)
    if (!extended) return document
    return document.received("", JsonObject(root.filterKeys(extension::matches)), root)
}

private fun Url.endpoint(path: String) = Url(toString() + path.trimStart('/'))
