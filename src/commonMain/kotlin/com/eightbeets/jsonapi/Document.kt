package com.eightbeets.jsonapi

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
data class Resource(
    val type: String,
    val id: String? = null,
    val attributes: JsonObject = emptyAttributes,
    val relationships: Map<String, Relationship> = emptyMap(),
    @Serializable(with = LinksSerializer::class) val links: Links = emptyMap(),
    val meta: JsonObject? = null,
    val lid: String? = null,
) {
    /** The server [id]. Throws if it is absent. */
    val requiredId: String get() = requireNotNull(id)

    internal fun forEachIdentity(visit: (ResourceIdentifier) -> Unit) {
        require(id != null || lid != null) { "A linked resource needs id or lid" }
        id?.let { visit(ResourceIdentifier(type, it)) }
        lid?.let { visit(ResourceIdentifier(type, lid = it)) }
    }

    /** The only identifier in the relationship [name]. Throws if there is not exactly one. */
    fun reference(name: String): ResourceIdentifier = references(name).single()

    /** The identifiers in the relationship [name], or an empty list if it is missing or null. */
    fun references(name: String): List<ResourceIdentifier> =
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
class Document(
    val data: JsonElement = JsonNull,
    val meta: JsonObject = emptyAttributes,
    @Serializable(with = LinksSerializer::class) val links: Links = emptyMap(),
    internal val included: List<Resource> = emptyList(),
    val jsonapi: JsonApiInfo? = null,
) {
    @Transient
    internal var requestUrl: String = ""

    /** Namespaced top-level members from a negotiated response, kept as opaque JSON. */
    @Transient
    var extensions: JsonObject = emptyAttributes
        internal set

    /** Original negotiated document, including nested extension members. */
    @Transient
    var extendedDocument: JsonObject? = null
        internal set

    /** The primary resources: none for null data, one for an object, or all of an array. */
    val resources: List<Resource> by lazy { data.asList<Resource>() }
    private val index by lazy {
        buildMap {
            for (resource in included) {
                resource.forEachIdentity { put(it, resource) }
            }
        }
    }

    /** The only primary resource. Throws if there is not exactly one. */
    fun single(): Resource = resources.single()

    /** Find an included resource. */
    operator fun get(identifier: ResourceIdentifier): Resource? = index[identifier.key()]

    /** Included resources for a relationship, in order. References that were not included are null. */
    fun related(resource: Resource, name: String): List<Resource?> =
        resource.references(name).map(::get)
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
data class ApiError(
    val code: String? = null,
    val title: String? = null,
    val status: String? = null,
    val source: ErrorSource? = null,
    val id: String? = null,
    val detail: String? = null,
    @Serializable(with = LinksSerializer::class) val links: Links = emptyMap(),
    val meta: JsonObject? = null,
)

/**
 * The part of a request that caused an error.
 *
 * @property pointer a JSON Pointer into the request document
 * @property parameter the query parameter
 * @property header the request header
 */
@Serializable
data class ErrorSource(
    val pointer: String? = null,
    val parameter: String? = null,
    val header: String? = null,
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
data class ErrorDocument(
    val errors: List<ApiError> = emptyList(),
    val meta: JsonObject? = null,
    @Serializable(with = LinksSerializer::class) val links: Links = emptyMap(),
    val jsonapi: JsonApiInfo? = null,
)

/**
 * An unsuccessful HTTP response.
 *
 * @property status the HTTP status
 * @property errors the parsed errors, empty if the response was not JSON:API
 * @property retryAfterSeconds the `Retry-After` header when it is a number of seconds
 * @property document the full error document
 */
class ApiException(
    val status: Int,
    val errors: List<ApiError>,
    val retryAfterSeconds: Long?,
    val document: ErrorDocument = ErrorDocument(errors),
) : Exception("HTTP $status") {
    /** The application code of the first error. */
    val code: String? get() = errors.firstOrNull()?.code
}
