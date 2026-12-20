package com.eightbeets.jsonapi

import dev.drewhamilton.poko.Poko
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * What a server reports about its JSON:API implementation.
 *
 * @property version the highest supported version
 * @property ext the URIs of applied extensions
 * @property profile the URIs of applied profiles
 * @property meta non-standard information
 */
@Serializable
@Poko public class JsonApiInfo(
    public val version: String? = null,
    public val ext: List<String> = emptyList(),
    public val profile: List<String> = emptyList(),
    public val meta: JsonObject? = null,
)

private const val MAX_ALTERNATIVE = 999
private const val PRECISION = 3
private val uri = Regex("""[a-zA-Z][a-zA-Z0-9+.-]*:[^\s"\\<>]+""")

/**
 * The representations to ask for.
 *
 * @param extensions the URIs of extensions that your code implements
 * @param profiles the URIs of profiles to request
 * @param alternatives other acceptable representations, with a lower preference
 */
public class Negotiation(
    extensions: Set<String> = emptySet(),
    profiles: Set<String> = emptySet(),
    alternatives: List<Preference> = emptyList(),
) {
    /**
     * A less preferred representation.
     *
     * @param format the representation
     * @param weight the preference in thousandths, from 1 to 999. The primary representation has 1000
     */
    public class Preference(internal val format: Negotiation, internal val weight: Int) {
        init {
            require(weight in 1..MAX_ALTERNATIVE)
        }
    }

    private val supported = extensions.toSet()
    internal val mediaType = ContentType.parse("application/vnd.api+json")
        .withUris("ext", supported)
        .withUris("profile", profiles)

    internal val accept = buildString {
        append(mediaType)
        for (option in alternatives) {
            append(", ").append(option.format.mediaType).append(";q=0.")
            append(option.weight.toString().padStart(PRECISION, '0'))
        }
    }
    private val accepted = setOf(supported) + alternatives.map { it.format.supported }

    private fun ContentType.withUris(name: String, values: Set<String>): ContentType {
        require(values.all(uri::matches)) { "Expected absolute URIs for $name" }
        return if (values.isEmpty()) this else withParameter(name, values.joinToString(" "))
    }

    internal fun checkResponse(type: ContentType?) {
        val extensions = type?.parameter("ext") ?: return
        require(accepted.any { it.containsAll(extensions.split(' ')) }) { "Unsupported JSON:API extension" }
    }
}

internal fun checkStatus(method: HttpMethod, status: HttpStatusCode) {
    if (!status.isSuccess()) return
    val allowed = when (method) {
        HttpMethod.Get -> setOf(HttpStatusCode.OK)

        HttpMethod.Post -> setOf(
            HttpStatusCode.OK,
            HttpStatusCode.Created,
            HttpStatusCode.Accepted,
            HttpStatusCode.NoContent,
        )

        else -> setOf(HttpStatusCode.OK, HttpStatusCode.Accepted, HttpStatusCode.NoContent)
    }
    require(status in allowed) { "Unexpected $status for $method" }
}
