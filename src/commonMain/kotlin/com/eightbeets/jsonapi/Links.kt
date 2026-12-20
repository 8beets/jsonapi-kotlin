package com.eightbeets.jsonapi

import dev.drewhamilton.poko.Poko
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.buildJsonObject

/** Links by name. An explicit null means that the link does not exist. */
public typealias Links = Map<String, Link?>

internal object LinksSerializer : KSerializer<Links> by
MapSerializer(String.serializer(), LinkSerializer.nullable)

/**
 * A JSON:API link. A plain string link only has [href].
 *
 * @property href the target URL
 * @property rel the link relation type
 * @property describedby a link to a description of the target
 * @property title a human-readable label
 * @property type the media type of the target
 * @property hreflang the languages of the target
 * @property meta non-standard information
 */
@Serializable
@Poko public class Link(
    public val href: String,
    public val rel: String? = null,
    public val describedby: JsonElement? = null,
    public val title: String? = null,
    public val type: String? = null,
    public val hreflang: List<String> = emptyList(),
    public val meta: JsonObject? = null,
)

/** Normalize both JSON:API link forms and the single-language shorthand. */
internal object LinkSerializer : JsonTransformingSerializer<Link>(Link.serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement = when {
        element is JsonPrimitive && element.isString -> buildJsonObject { put("href", element) }
        element is JsonObject -> normalizeLanguage(element)
        else -> element
    }

    private fun normalizeLanguage(link: JsonObject): JsonObject {
        val language = link["hreflang"]
        if (language !is JsonPrimitive || !language.isString) return link
        return JsonObject(link + ("hreflang" to JsonArray(listOf(language))))
    }
}
