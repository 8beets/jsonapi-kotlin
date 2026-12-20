package com.eightbeets.jsonapi

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * A reference to a resource. It needs an [id], a [lid] or both.
 *
 * @property type the JSON:API type
 * @property id the server's identifier
 * @property lid an identifier that is only valid within one document
 * @property meta non-standard information
 */
@Serializable
data class ResourceIdentifier(
    val type: String,
    val id: String? = null,
    val lid: String? = null,
    val meta: JsonObject? = null,
) {
    init {
        require(id != null || lid != null) { "A reference needs id or lid" }
    }

    /** The server [id]. Throws if it is absent. */
    val requiredId: String get() = requireNotNull(id)

    internal fun key() = when {
        id != null && lid != null -> ResourceIdentifier(type, id)
        meta != null -> copy(meta = null)
        else -> this
    }
}
