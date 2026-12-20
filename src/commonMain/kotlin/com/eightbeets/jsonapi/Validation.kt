package com.eightbeets.jsonapi

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

private val documentMembers = setOf("data", "meta", "errors")

/** Checks of the JSON:API document structure. They do not cover a particular server's schema. */
public enum class Validation {
    /** Every included resource must be reachable from the primary data. */
    Strict,

    /** Skip the reachability check, because sparse fieldsets can remove the linking relationships. */
    SparseFieldsets,

    ;

    /** Check a success or error document. Throws [JsonApiProtocolException] if it is invalid. */
    public fun validate(body: String): Unit = fromServer {
        val root = json.parseToJsonElement(body).jsonObject
        if ("errors" in root) decodeFailure(root) else decodeSuccess(root, false)
    }

    internal fun decodeFailure(root: JsonObject): ErrorDocument {
        checkEnvelope(root)
        require("errors" in root) { "Expected a JSON:API error document" }
        val document = json.decodeFromJsonElement<ErrorDocument>(root)
        require(document.errors.none { it == ApiError() }) { "Expected a JSON:API error member" }
        return document
    }

    internal fun decodeSuccess(root: JsonObject, extended: Boolean): Document {
        checkEnvelope(root, extended)
        require("errors" !in root) { "Unexpected error document in success response" }
        return json.decodeFromJsonElement<Document>(root).also(::checkResources)
    }

    private fun checkEnvelope(root: JsonObject, extended: Boolean = false) {
        require(
            root.keys.any {
                it in documentMembers || (extended && extension.matches(it))
            },
        ) { "Expected data, meta or errors" }
        require("errors" !in root || "data" !in root) { "Cannot combine errors and data" }
        require("included" !in root || "data" in root) { "Included resources require primary data" }
        root["meta"]?.let { require(it is JsonObject) { "Expected a metadata object" } }
    }

    private fun checkResources(document: Document) {
        val aliases = Aliases()
        val rows = document.resources + document.included
        val nodes = rows.map { row ->
            requireNotNull(row.id) { "A server resource requires an id" }
            aliases.register(ResourceIdentifier(row.type, row.id, row.lid))
            Node(checkFields(row, aliases))
        }
        val index = mutableMapOf<ResourceIdentifier, Node>()
        rows.forEachIndexed { i, row ->
            val key = aliases.canonical(ResourceIdentifier(row.type, row.id, row.lid))
            require(index.put(key, nodes[i]) == null) { "Duplicate identity $key" }
            nodes[i].groups.forEach { checkTargets(it, aliases) }
        }
        if (this == Strict) checkReachability(nodes.take(document.resources.size), index, aliases)
    }

    internal fun checkWrite(resource: Resource, patch: Boolean) {
        if (patch) requireNotNull(resource.id) { "PATCH requires a server id" }
        val aliases = Aliases()
        resource.id?.let { aliases.register(ResourceIdentifier(resource.type, it, resource.lid)) }
        checkFields(resource, aliases).forEach { checkTargets(it, aliases) }
    }
}

internal fun checkTargets(targets: List<ResourceIdentifier>, aliases: Aliases = Aliases()) {
    targets.forEach {
        checkName(it.type)
        aliases.register(it)
    }
    require(targets.map(aliases::canonical).distinct().size == targets.size) { "Repeated linkage" }
}

private class Node(val groups: List<List<ResourceIdentifier>>)

/** Walk outward from primary data so disconnected cycles cannot satisfy full linkage. */
private fun checkReachability(roots: List<Node>, index: Map<ResourceIdentifier, Node>, aliases: Aliases) {
    val queue = ArrayDeque<Node>()
    val seen = mutableSetOf<Node>()
    fun enqueue(key: ResourceIdentifier) {
        val node = index[aliases.canonical(key)] ?: return // Linkage need not be included.
        if (seen.add(node)) queue.addLast(node)
    }
    seen.addAll(roots)
    queue.addAll(roots)
    while (queue.isNotEmpty()) queue.removeFirst().groups.forEach { it.forEach(::enqueue) }
    require(seen.size == index.size) {
        "Included resource unreachable from primary data"
    }
}
