package com.eightbeets.jsonapi

import dev.drewhamilton.poko.Poko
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
@Poko public class ResourceIdentifier(
    public val type: String,
    public val id: String? = null,
    public val lid: String? = null,
    public val meta: JsonObject? = null,
) {
    init {
        require(id != null || lid != null) { "A reference needs id or lid" }
    }

    /** The server [id]. Throws if it is absent. */
    public val requiredId: String get() = requireNotNull(id)

    internal fun key() = when {
        id != null && lid != null -> ResourceIdentifier(type, id)
        meta != null -> ResourceIdentifier(type, id, lid)
        else -> this
    }
}
