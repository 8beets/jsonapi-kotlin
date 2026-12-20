package com.eightbeets.jsonapi

import dev.drewhamilton.poko.Poko
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders

/** The outcome of a read that sent a saved entity tag. */
public sealed interface Conditional<out T> {
    /**
     * The server returned a representation.
     *
     * @property value the new representation
     * @property etag the tag to send next time, or null if the server supplied no usable one
     */
    @Poko public class Modified<T>(public val value: T, public val etag: String?) : Conditional<T>

    /**
     * The saved representation is still current.
     *
     * @property etag the confirmed tag to keep with the saved representation
     */
    @Poko public class NotModified(public val etag: String) : Conditional<Nothing>
}

private val tagPattern = Regex("(?:W/)?\"[!#-~\\x80-\\xFF]*\"")

internal fun String.checkedTag(strong: Boolean = false): String {
    require(tagPattern.matches(this) && (!strong || !startsWith("W/"))) { "Invalid entity tag" }
    return this
}

internal val Headers.entityTag get() = get(HttpHeaders.ETag)?.takeIf(tagPattern::matches)

internal fun Headers.storable(): Boolean {
    val directives = getAll(HttpHeaders.CacheControl).orEmpty().flatMap { it.split(',') }
    val vary = getAll(HttpHeaders.Vary).orEmpty().flatMap { it.split(',') }
    return directives.none { it.trim().equals("no-store", true) } &&
        vary.all { it.trim().lowercase() in setOf("accept", "accept-language", "authorization", "accept-encoding") }
}
