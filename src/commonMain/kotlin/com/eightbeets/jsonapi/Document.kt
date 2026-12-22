package com.eightbeets.jsonapi

import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

private val emptyAttributes = JsonObject(emptyMap())
internal val json = Json { ignoreUnknownKeys = true }

private inline fun <reified T> JsonElement.asList(): List<T> = when (this) {
    JsonNull -> emptyList()
    is JsonArray -> json.decodeFromJsonElement<List<T>>(this)
    else -> listOf(json.decodeFromJsonElement<T>(this))
}

/**
 * A JSON:API resource object.
 *
 * @property type the JSON:API type
 * @property id the server's identifier, absent on a resource that has not been created yet
 * @property attributes the undecoded attributes. See [decode]
 * @property relationships the relationships by name. See [linkage]
 * @property links the resource links by name
 * @property meta non-standard information
 * @property lid an identifier that is only valid within one document
 */
@Serializable
@Poko public class Resource(
    public val type: String,
    public val id: String? = null,
    public val attributes: JsonObject = emptyAttributes,
    public val relationships: Map<String, Relationship> = emptyMap(),
    @Serializable(with = LinksSerializer::class) public val links: Links = emptyMap(),
    public val meta: JsonObject? = null,
    public val lid: String? = null,
) {
    /** The server [id]. Throws if it is absent. */
    public val requiredId: String get() = requireNotNull(id)

    internal fun forEachIdentity(visit: (ResourceIdentifier) -> Unit) {
        require(id != null || lid != null) { "A linked resource needs id or lid" }
        id?.let { visit(ResourceIdentifier(type, it)) }
        lid?.let { visit(ResourceIdentifier(type, lid = it)) }
    }

    /** The only identifier in the relationship [name]. Throws if there is not exactly one. */
    public fun reference(name: String): ResourceIdentifier = references(name).single()

    /** The identifiers in the relationship [name], or an empty list if it is missing or null. */
    public fun references(name: String): List<ResourceIdentifier> =
        relationships[name]?.data?.asList<ResourceIdentifier>().orEmpty()
}

/**
 * A successful JSON:API document.
 *
 * @property data the undecoded primary data. See [resources]
 * @property meta non-standard information
 * @property links the top-level links by name, including pagination
 * @property jsonapi what the server reports about its implementation
 */
@Serializable
public class Document internal constructor(
    public val data: JsonElement = JsonNull,
    public val meta: JsonObject = emptyAttributes,
    @Serializable(with = LinksSerializer::class) public val links: Links = emptyMap(),
    internal val included: List<Resource> = emptyList(),
    public val jsonapi: JsonApiInfo? = null,
    @Transient internal val requestUrl: String = "",
    /** Namespaced top-level members from a negotiated response, kept as opaque JSON. */
    @Transient public val extensions: JsonObject = emptyAttributes,
    /** Original negotiated document, including nested extension members. */
    @Transient public val extendedDocument: JsonObject? = null,
) {
    /** Build a document, for example as a test fixture. */
    public constructor(
        data: JsonElement = JsonNull,
        meta: JsonObject = emptyAttributes,
        links: Links = emptyMap(),
        included: List<Resource> = emptyList(),
        jsonapi: JsonApiInfo? = null,
    ) : this(data, meta, links, included, jsonapi, "")

    /** The same document, tagged with the request it answered and its negotiated extension members. */
    internal fun received(
        requestUrl: String,
        extensions: JsonObject = this.extensions,
        extendedDocument: JsonObject? = this.extendedDocument,
    ) = Document(data, meta, links, included, jsonapi, requestUrl, extensions, extendedDocument)

    /** The primary resources: none for null data, one for an object, or all of an array. */
    public val resources: List<Resource> by lazy { data.asList<Resource>() }
    private val index by lazy {
        buildMap {
            for (resource in included) {
                resource.forEachIdentity { put(it, resource) }
            }
        }
    }

    /** The only primary resource. Throws if there is not exactly one. */
    public fun single(): Resource = resources.single()

    /** Find an included resource. */
    public operator fun get(identifier: ResourceIdentifier): Resource? = index[identifier.key()]

    /** Included resources for a relationship, in order. References that were not included are null. */
    public fun related(resource: Resource, name: String): List<Resource?> = resource.references(name).map(::get)
}

/**
 * A JSON:API error object. Every member is optional.
 *
 * @property code the application's error code
 * @property title a summary that stays the same for every occurrence
 * @property status the HTTP status as text
 * @property source the part of the request that caused the error
 * @property id an identifier for this occurrence
 * @property detail an explanation of this occurrence
 * @property links the error links by name
 * @property meta non-standard information
 */
@Serializable
@Poko public class ApiError(
    public val code: String? = null,
    public val title: String? = null,
    public val status: String? = null,
    public val source: ErrorSource? = null,
    public val id: String? = null,
    public val detail: String? = null,
    @Serializable(with = LinksSerializer::class) public val links: Links = emptyMap(),
    public val meta: JsonObject? = null,
)

/**
 * The part of a request that caused an error.
 *
 * @property pointer a JSON Pointer into the request document
 * @property parameter the query parameter
 * @property header the request header
 */
@Serializable
@Poko public class ErrorSource(
    public val pointer: String? = null,
    public val parameter: String? = null,
    public val header: String? = null,
)

/**
 * A JSON:API error document.
 *
 * @property errors the reported errors, empty if the response was not JSON:API
 * @property meta non-standard information
 * @property links the top-level links by name
 * @property jsonapi what the server reports about its implementation
 */
@Serializable
@Poko public class ErrorDocument(
    public val errors: List<ApiError> = emptyList(),
    public val meta: JsonObject? = null,
    @Serializable(with = LinksSerializer::class) public val links: Links = emptyMap(),
    public val jsonapi: JsonApiInfo? = null,
)

/**
 * An unsuccessful HTTP response.
 *
 * @property status the HTTP status
 * @property errors the parsed errors, empty if the response was not JSON:API
 * @property retryAfterSeconds the `Retry-After` header when it is a number of seconds
 * @property document the full error document
 */
public class ApiException(
    public val status: Int,
    public val errors: List<ApiError>,
    public val retryAfterSeconds: Long?,
    public val document: ErrorDocument = ErrorDocument(errors),
) : Exception("HTTP $status") {
    /** The application code of the first error. */
    public val code: String? get() = errors.firstOrNull()?.code

    /** Whether any error has the exact, case-sensitive application [code]. */
    public fun hasCode(code: String): Boolean = errors.any { it.code == code }

    /** All errors with this exact JSON [pointer] into the request document, in response order. */
    public fun errorsAt(pointer: String): List<ApiError> = errors.filter { it.source?.pointer == pointer }

    /** All errors for the query parameter with this exact [name], in response order. */
    public fun errorsForParameter(name: String): List<ApiError> = errors.filter { it.source?.parameter == name }
}
