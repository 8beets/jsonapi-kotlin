package com.eightbeets.jsonapi

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transform
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.serializer
import kotlin.reflect.KProperty1

/**
 * Bind a collection path to the attributes type [T].
 *
 * @param path the collection path below the base URL
 * @param type the JSON:API type, which defaults to the last path segment
 */
public inline fun <reified T> JsonApiClient.endpoint(
    path: String,
    type: String = path.substringAfterLast('/'),
): Endpoint<T> = Endpoint(this, path, type, serializer<T>())

/**
 * Typed operations on one collection. Create it with [endpoint].
 *
 * @param client the client that sends the requests
 * @param path the collection path below the base URL
 * @param type the JSON:API type of the collection
 * @param serializer the serializer for the attributes
 */
public class Endpoint<T>(
    private val client: JsonApiClient,
    private val path: String,
    type: String,
    private val serializer: KSerializer<T>,
) {
    private val resource = ResourceType(type, serializer)

    init {
        checkName(type)
        require(path.isNotBlank() && !path.endsWith('/') && '?' !in path && '#' !in path)
    }

    private fun member(id: String): String {
        require(id.isNotEmpty() && id != "." && id != ".." && id.none { it in "/\\%" })
        return "$path/${id.encodeURLPathPart()}"
    }

    /** Read one resource. Throws [ApiException] for an HTTP failure. */
    public suspend fun find(id: String, build: EndpointQuery<T>.() -> Unit = {}): DecodedResource<T> {
        val document = client.get(member(id)) { EndpointQuery(this, resource).build() }
        return decode(id, document)
    }

    /** Read one resource unless the copy saved with [etag] is still current. */
    public suspend fun findIfChanged(
        id: String,
        etag: String? = null,
        build: EndpointQuery<T>.() -> Unit = {},
    ): Conditional<DecodedResource<T>> {
        val parameters = query { EndpointQuery(this, resource).build() }
        return when (val result = client.getIfChanged(member(id), etag, parameters)) {
            is Conditional.Modified -> Conditional.Modified(decode(id, result.value), result.etag)
            is Conditional.NotModified -> result
        }
    }

    private fun decode(id: String, document: Document): DecodedResource<T> = fromServer {
        protocol(document.data is JsonObject) { "Expected a single resource object" }
        val row = document.single()
        protocol(row.id == id) { "Unexpected resource id" }
        row.decode(resource)
    }

    /** Collect resources across pages. Stop collecting to avoid fetching further pages. */
    public fun list(build: EndpointQuery<T>.() -> Unit = {}): Flow<DecodedResource<T>> =
        client.pages(path) { EndpointQuery(this, resource).build() }.transform { document ->
            protocol(document.data is JsonArray) { "Expected a resource collection" }
            for (row in document.resources) emit(fromServer { row.decode(resource) })
        }

    /** POST a new resource. */
    public suspend fun create(value: T): ApiResult {
        val attributes = json.encodeToJsonElement(serializer, value).jsonObject
        return write(HttpMethod.Post, path, Resource(resource.name, attributes = attributes))
    }

    /** PATCH only the attributes assigned in [build]. */
    public suspend fun patch(id: String, build: Patch<T>.() -> Unit): ApiResult = patch(id, null, build)

    /** PATCH only if [ifMatch], a strong quoted entity tag, is still current. */
    public suspend fun patch(id: String, ifMatch: String?, build: Patch<T>.() -> Unit): ApiResult {
        val address = member(id)
        val attributes = Patch<T>(serializer).apply(build).attributes()
        return write(HttpMethod.Patch, address, Resource(resource.name, id, attributes), ifMatch)
    }

    private suspend fun write(
        method: HttpMethod,
        address: String,
        payload: Resource,
        ifMatch: String? = null,
    ): ApiResult {
        val result = client.writeResult(method, address, payload, ifMatch)
        val document = when (result) {
            is ApiResult.Created -> result.document
            is ApiResult.Ok -> result.document
            else -> return result
        }
        if (document.data != JsonNull) {
            protocol(document.data is JsonObject) { "Expected a single resource object" }
            val row = document.single()
            protocol(row.type == resource.name && (payload.id == null || row.id == payload.id)) {
                "Write response identity mismatch"
            }
        }
        return result
    }

    /** DELETE a resource. */
    public suspend fun delete(id: String): ApiResult = delete(id, null)

    /** DELETE only if [ifMatch], a strong quoted entity tag, is still current. */
    public suspend fun delete(id: String, ifMatch: String?): ApiResult =
        client.writeResult(HttpMethod.Delete, member(id), null, ifMatch)
}

/** Keeps nested builders from calling each other's functions by accident. */
@DslMarker
public annotation class JsonApiDsl

/** Query options checked against the attributes type. Property names must match the wire names. */
@JsonApiDsl
public class EndpointQuery<T> internal constructor(private val query: Query, private val type: ResourceType<T>) {
    /** Add a sort field. The first one added has priority. */
    public fun sort(property: KProperty1<T, *>, direction: Direction = Direction.Ascending): Unit =
        query.sort(property.name, direction)

    /** Ask for only these attributes. [T] needs defaults for the others. */
    public fun fields(vararg properties: KProperty1<T, *>): Unit = query.fields(type, *properties)

    /** Use the underlying query for wire names, nested paths and server-specific filters. */
    public fun query(build: Query.() -> Unit): Unit = query.build()
}
