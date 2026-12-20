package com.eightbeets.jsonapi

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

private const val EDGE = "[A-Za-z0-9\\u0080-\\uFFFF]"
private val member = Regex("$EDGE(?:[A-Za-z0-9\\u0080-\\uFFFF _-]*$EDGE)?")
internal val extension = Regex("[A-Za-z0-9]+:${member.pattern}")
private val reserved = setOf("id", "type")

internal fun checkName(name: String) {
    require(member.matches(name)) { "Invalid JSON:API member name: $name" }
}

private fun checkAttribute(value: JsonElement) {
    when (value) {
        is JsonArray -> value.forEach(::checkAttribute)

        is JsonObject -> value.forEach { (key, child) ->
            require(key != "links" && key != "relationships") { "Reserved attribute member $key" }
            checkName(key)
            checkAttribute(child)
        }

        else -> Unit
    }
}

internal fun checkFields(resource: Resource, aliases: Aliases): List<List<ResourceIdentifier>> {
    checkName(resource.type)
    val attributes = resource.attributes
    val relationships = resource.relationships
    require((attributes.keys + relationships.keys).none { it in reserved }) { "Reserved field name" }
    require(attributes.keys.intersect(relationships.keys).isEmpty()) { "Attribute and relationship names overlap" }
    checkAttribute(attributes)
    return relationships.map { (name, relationship) ->
        checkName(name)
        require(relationship.data != null || relationship.links.isNotEmpty() || relationship.meta != null) {
            "Empty relationship $name"
        }
        checkLinkage(relationship.data)
        resource.references(name).onEach(aliases::register)
    }
}

private val identifierFields = setOf("type", "id", "lid", "meta")

private fun checkLinkage(data: JsonElement?) {
    when (data) {
        null, JsonNull -> return
        is JsonArray -> data.forEach { checkIdentifier(it.jsonObject) }
        else -> checkIdentifier(data.jsonObject)
    }
}

private fun checkIdentifier(row: JsonObject) {
    require(row.keys.all { it in identifierFields || extension.matches(it) }) { "Expected resource linkage" }
    row["meta"]?.let { require(it is JsonObject) }
}

/** Enforce a one-to-one mapping for all declared aliases, including unresolved references. */
internal class Aliases {
    private val pairs = mutableMapOf<ResourceIdentifier, ResourceIdentifier>()

    fun register(ref: ResourceIdentifier) {
        val id = ref.id ?: return
        val lid = ref.lid ?: return
        val server = ResourceIdentifier(ref.type, id)
        val local = ResourceIdentifier(ref.type, lid = lid)
        bind(server, local)
        bind(local, server)
    }

    private fun bind(key: ResourceIdentifier, value: ResourceIdentifier) {
        require(pairs.getOrPut(key) { value } == value) { "Conflicting id/lid pair for $key" }
    }

    fun canonical(ref: ResourceIdentifier): ResourceIdentifier {
        val key = ref.key()
        return if (key.id == null) pairs[key] ?: key else key
    }
}
