package com.eightbeets.jsonapi

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject

/**
 * A relationship object. See [linkage] for typed access.
 *
 * @property data the undecoded linkage. Kotlin null means it was omitted, and `JsonNull` is an empty to-one relationship
 * @property links the relationship links by name
 * @property meta non-standard information
 */
@Serializable(with = RelationshipSerializer::class)
data class Relationship(
    val data: JsonElement? = null,
    val links: Links = emptyMap(),
    val meta: JsonObject? = null,
)

internal object RelationshipSerializer : KSerializer<Relationship> {
    override val descriptor = JsonObject.serializer().descriptor

    override fun deserialize(decoder: Decoder): Relationship {
        val fields = decoder.decodeSerializableValue(JsonObject.serializer())
        return Relationship(
            fields["data"],
            fields["links"]?.let { json.decodeFromJsonElement(LinksSerializer, it) }.orEmpty(),
            fields["meta"]?.jsonObject,
        )
    }

    override fun serialize(encoder: Encoder, value: Relationship) {
        encoder.encodeSerializableValue(JsonObject.serializer(), buildJsonObject {
            value.data?.let { put("data", it) }
            if (value.links.isNotEmpty()) put("links", json.encodeToJsonElement(LinksSerializer, value.links))
            value.meta?.let { put("meta", it) }
        })
    }
}
