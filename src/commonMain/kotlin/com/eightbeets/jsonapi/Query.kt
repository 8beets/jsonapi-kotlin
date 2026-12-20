package com.eightbeets.jsonapi

import kotlin.reflect.KProperty1

/** The order of a sort field. */
public enum class Direction {
    /** Smallest first. */
    Ascending,

    /** Largest first. */
    Descending,
}

/** Builds query parameters. Pass raw values, because the client encodes them. */
public class Query internal constructor() {
    private val values = mutableMapOf<String, String>()
    private val includes = linkedSetOf<String>()
    private val order = mutableListOf<String>()

    /** Ask for related resources by relationship path, such as `comments.author`. */
    public fun include(vararg paths: String) {
        paths.forEach { path ->
            path.split('.').forEach(::checkName)
            includes += path
        }
        values["include"] = includes.joinToString(",")
    }

    /** Ask for only these fields of a JSON:API type, by wire name. */
    public fun fields(type: String, vararg names: String): Unit = setFields(type, names.asList())

    private fun setFields(type: String, names: List<String>) {
        checkName(type)
        names.forEach(::checkName)
        values["fields[$type]"] = names.distinct().joinToString(",")
    }

    /** Ask for only these properties. Use wire names instead for properties renamed with `@SerialName`. */
    public fun <T> fields(type: String, first: KProperty1<T, *>, vararg rest: KProperty1<T, *>): Unit =
        setFields(type, listOf(first.name) + rest.map { it.name })

    /** Ask for only these properties of the type used for decoding. */
    public fun <T> fields(type: ResourceType<T>, vararg properties: KProperty1<T, *>): Unit =
        setFields(type.name, properties.map { it.name })

    /** Add a sort field. The first one added has priority. */
    public fun sort(path: String, direction: Direction = Direction.Ascending) {
        path.split('.').forEach(::checkName)
        order += if (direction == Direction.Descending) "-$path" else path
        values["sort"] = order.joinToString(",")
    }

    /** Set `filter[name]`. The server defines the names and their meaning. */
    public fun filter(name: String, value: String) {
        checkName(name)
        values["filter[$name]"] = value
    }

    /** Set `page[name]`. The server defines the names and their meaning. */
    public fun page(name: String, value: String) {
        checkName(name)
        values["page[$name]"] = value
    }

    internal fun snapshot(): Map<String, String> = values.toMap()
}

/** Build parameters for the client functions that take a map. */
public fun query(build: Query.() -> Unit): Map<String, String> = Query().apply(build).snapshot()

/** Read a document with query options. Throws [ApiException] for an HTTP failure. */
public suspend fun JsonApiClient.get(path: String, build: Query.() -> Unit): Document = get(path, query(build))
