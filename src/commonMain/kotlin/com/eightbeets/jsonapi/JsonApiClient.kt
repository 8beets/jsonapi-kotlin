package com.eightbeets.jsonapi

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.isSuccess
import kotlinx.serialization.json.JsonArray

private val relationshipMethods = setOf(HttpMethod.Post, HttpMethod.Patch, HttpMethod.Delete)

private val writeMethods = setOf(HttpMethod.Post, HttpMethod.Patch, HttpMethod.Put, HttpMethod.Delete)

private inline fun <reified T> encodeData(data: T) = json.encodeToString(mapOf("data" to data))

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
    private val validation = settings.validation
    private val decoder = ResponseDecoder(validation, settings.negotiation)

    private val cache = settings.cache.let { if (it.entries == 0) null else RevalidationCache(it.entries, it.bytes) }

    private val root = Url(baseUrl.trimEnd('/') + "/").also {
        require(it.protocol == URLProtocol.HTTPS || (settings.allowCleartext && it.protocol == URLProtocol.HTTP)) {
            "The base URL must use HTTPS"
        }
        require(it.user == null && it.parameters.isEmpty() && it.fragment.isEmpty()) {
            "The base URL cannot contain credentials, a query or a fragment"
        }
    }
    private val transport = Transport(settings, root)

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

    /**
     * Send a resource only if [ifMatch], a strong quoted entity tag, is still current. Null sends it
     * unconditionally.
     */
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
        val document = requireNotNull(decoder.decode(HttpMethod.Get, response).documentOrThrow())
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
        val tag = response.headers.entityTag?.takeIf { cache != null && response.headers.storable() }
        return when {
            response.status == HttpStatusCode.NotModified -> revalidated(response, previous)
            tag == null -> RevalidationCache.Response(decoder.decode(HttpMethod.Get, response), null)
            else -> stored(response, tag)
        }
    }

    /** Reuse the saved document after a `304`, keeping it only if the response may be stored. */
    private fun revalidated(response: HttpResponse, previous: RevalidationCache.Entry?): RevalidationCache.Response {
        val tag = response.confirmedTag(previous?.tag)
        val saved = requireNotNull(previous)
        val entry = RevalidationCache.Entry(tag, saved.document, saved.bytes).takeIf { response.headers.storable() }
        return RevalidationCache.Response(ApiResult.Ok(saved.document), entry)
    }

    private suspend fun stored(response: HttpResponse, tag: String): RevalidationCache.Response {
        val bytes = response.bodyAsBytes()
        val result = decoder.decode(HttpMethod.Get, response, bytes)
        val entry = if (result is ApiResult.Ok) RevalidationCache.Entry(tag, result.document, bytes.size) else null
        return RevalidationCache.Response(result, entry)
    }

    private suspend fun fetch(url: Url, credential: Auth.Credential?, tag: String?): HttpResponse {
        val response = transport.send(HttpMethod.Get, url, credential, precondition = Precondition.ifNoneMatch(tag))
        val renewed = credential?.takeIf { response.status == HttpStatusCode.Unauthorized }?.let { auth?.renew(it) }
        return if (renewed == null) response else refetch(url, renewed)
    }

    private suspend fun refetch(url: Url, credential: Auth.Credential): HttpResponse {
        cache?.invalidate()
        // A different credential must never reuse the previous representation.
        return transport.send(HttpMethod.Get, url, credential).also {
            protocol(it.status != HttpStatusCode.NotModified) { "304 response to a request without a validator" }
        }
    }

    private suspend fun request(verb: HttpMethod, url: Url, payload: String?, ifMatch: String? = null): ApiResult {
        val precondition = Precondition.ifMatch(ifMatch?.checkedTag(strong = true))
        val response = transport.send(verb, url, auth?.current(), payload, precondition)
        if (response.status.isSuccess()) cache?.written(url.toString())
        return decoder.decode(verb, response)
    }

    /** Cancel shared reads and release the client. An engine passed to the constructor stays open. */
    override fun close() {
        cache?.close()
        transport.close()
    }
}
