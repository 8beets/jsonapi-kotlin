package com.eightbeets.jsonapi

import dev.drewhamilton.poko.Poko
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.decodeFromJsonElement

/** The shape of a JSON:API relationship's data member, independent of inclusion. */
public sealed interface Linkage<out T> {
    /** Either the relationship or its data member was absent. */
    public data object Omitted : Linkage<Nothing>

    /** An explicit null clears a to-one relationship. */
    public data object Null : Linkage<Nothing>

    /**
     * A to-one relationship with a target.
     *
     * @property value the target
     */
    @Poko public class One<T>(public val value: T) : Linkage<T>

    /**
     * A to-many relationship, which can be empty.
     *
     * @property values the targets in wire order
     */
    @Poko public class Many<T>(public val values: List<T>) : Linkage<T>
}

/** Transform linked values without collapsing null, omitted or empty collections. */
public inline fun <T, R> Linkage<T>.map(transform: (T) -> R): Linkage<R> = when (this) {
    Linkage.Omitted -> Linkage.Omitted
    Linkage.Null -> Linkage.Null
    is Linkage.One -> Linkage.One(transform(value))
    is Linkage.Many -> Linkage.Many(values.map(transform))
}

/** Read the identifiers of the relationship [name]. */
public fun Resource.linkage(name: String): Linkage<ResourceIdentifier> = when (val data = relationships[name]?.data) {
    null -> Linkage.Omitted
    JsonNull -> Linkage.Null
    is JsonArray -> Linkage.Many(json.decodeFromJsonElement<List<ResourceIdentifier>>(data))
    else -> Linkage.One(json.decodeFromJsonElement<ResourceIdentifier>(data))
}

/**
 * A relationship target.
 *
 * @property identifier the original identifier with its metadata
 * @property included the decoded resource, or null if the document does not include it
 */
@Poko public class Related<T>(public val identifier: ResourceIdentifier, public val included: DecodedResource<T>?)

/** Resolve a homogeneous relationship in wire order, checking even unresolved identifiers. */
public fun <T> Document.related(resource: Resource, name: String, type: ResourceType<T>): Linkage<Related<T>> =
    type.requireObject().let {
        fromServer {
            resource.linkage(name).map { ref ->
                protocol(ref.type == type.name) { "Expected ${type.name}, received ${ref.type}" }
                Related(ref, this[ref]?.decode(type))
            }
        }
    }
