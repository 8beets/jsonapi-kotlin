package com.eightbeets.jsonapi

import dev.drewhamilton.poko.Poko
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transform
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.serializer

/**
 * A resource with its attributes decoded.
 *
 * @property resource the original, with its identity, links, relationships and metadata
 * @property attributes the decoded attributes
 */
@Poko public class DecodedResource<T>(public val resource: Resource, public val attributes: T)

/**
 * Pairs a JSON:API type with the serializer for its attributes.
 *
 * @property name the JSON:API type
 */
public class ResourceType<T>(public val name: String, internal val strategy: DeserializationStrategy<T>) {
    /** Attributes are always a JSON object, so a primitive serializer is a mistake in the caller's code. */
    internal fun requireObject() {
        if (strategy.descriptor.kind is PrimitiveKind) {
            throw SerializationException("Expected an object serializer for $name attributes")
        }
    }
}

/** Describe the JSON:API type [name], whose attributes decode to [T]. */
public inline fun <reified T> resourceType(name: String): ResourceType<T> = ResourceType(name, serializer<T>())

/** Decode the attributes. Fails if this resource has a different JSON:API type. */
public fun <T> Resource.decode(type: ResourceType<T>): DecodedResource<T> {
    require(this.type == type.name) { "Expected ${type.name}, received ${this.type}" }
    type.requireObject()
    return DecodedResource(this, json.decodeFromJsonElement(type.strategy, attributes))
}

/** Collect documents page by page, following `next` links. Nothing is fetched ahead of the collector. */
public fun JsonApiClient.pages(path: String, build: Query.() -> Unit = {}): Flow<Document> {
    val parameters = query(build)
    return flow {
        val visited = mutableSetOf<String>()
        var document = get(path, parameters)
        while (true) {
            val current = document.requestUrl
            visited += current
            emit(document)
            val next = document.links["next"]?.href ?: break
            val address = resolve(next, current).toString()
            protocol(address !in visited) { "Repeated JSON:API pagination cursor" }
            document = fetchPage(address)
        }
    }
}

/** Collect decoded resources across pages, like [pages]. */
public fun <T> JsonApiClient.resources(
    path: String,
    type: ResourceType<T>,
    build: Query.() -> Unit = {},
): Flow<DecodedResource<T>> = type.also { it.requireObject() }.let { pages(path, build) }.transform { page ->
    for (row in page.resources) emit(fromServer { row.decode(type) })
}
