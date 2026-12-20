package com.eightbeets.jsonapi

import dev.drewhamilton.poko.Poko
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/** The URI of the JSON:API cursor pagination profile. */
public const val CURSOR_PROFILE: String = "https://jsonapi.org/profiles/ethanresnick/cursor-pagination/"

/** Ask for at most [value] resources per page. */
public fun Query.size(value: Int) {
    require(value > 0) { "Page size must be positive" }
    page("size", value.toString())
}

/** Start after [cursor], a raw opaque value. Combine with [before] for a range if the server supports it. */
public fun Query.after(cursor: String): Unit = page("after", cursor)

/** End before [cursor], a raw opaque value. */
public fun Query.before(cursor: String): Unit = page("before", cursor)

/**
 * An approximate collection size.
 *
 * @property bestGuess the estimate, if the server gave one
 */
@Serializable
@Poko public class EstimatedTotal(public val bestGuess: Long? = null)

/**
 * The `page` metadata defined by the cursor pagination profile.
 *
 * @property total the exact number of resources in the collection
 * @property estimatedTotal an approximate size when the exact one is unavailable
 * @property rangeTruncated whether a range request returned fewer resources than the range holds
 * @property cursor the opaque position of a resource
 * @property maxSize the largest page size the server allows, reported with an error
 */
@Serializable
@Poko public class CursorMetadata(
    public val total: Long? = null,
    public val estimatedTotal: EstimatedTotal? = null,
    public val rangeTruncated: Boolean = false,
    public val cursor: String? = null,
    public val maxSize: Int? = null,
)

/** Optional profile metadata on documents, resources, linkage, relationships and errors. */
public val JsonObject.cursorMetadata: CursorMetadata?
    get() = get("page")?.let { json.decodeFromJsonElement<CursorMetadata>(it) }

/** The position to pass to [after] or [before]. */
public val Resource.cursor: String? get() = meta?.cursorMetadata?.cursor

/** Request problems defined by the cursor pagination profile. */
public enum class CursorProblem {
    /** The server cannot paginate with the requested sort. */
    UnsupportedSort,

    /** The page size is above the server's limit. */
    MaxSizeExceeded,

    /** The server does not accept both bounds at once. */
    RangeNotSupported,

    /** A cursor or page size is invalid. */
    InvalidParameter,
}

/** Classify each error separately. Preserve the original source, detail and metadata. */
public val ApiError.cursorProblem: CursorProblem?
    get() = when (links["type"]?.href) {
        "${CURSOR_PROFILE}unsupported-sort" -> CursorProblem.UnsupportedSort
        "${CURSOR_PROFILE}max-size-exceeded" -> CursorProblem.MaxSizeExceeded
        "${CURSOR_PROFILE}range-pagination-not-supported" -> CursorProblem.RangeNotSupported
        else -> CursorProblem.InvalidParameter.takeIf { source?.parameter in cursorParameters }
    }

private val cursorParameters = setOf("page[after]", "page[before]", "page[size]")

/**
 * One page of a collection. Other pages load only on demand, through the server's own links.
 *
 * @property document the full page document
 */
public class CursorPage internal constructor(private val client: JsonApiClient, public val document: Document) {
    /** The primary resources on this page. */
    public val resources: List<Resource> get() = document.resources

    /** Totals and other page metadata, if the server sent any. */
    public val metadata: CursorMetadata? get() = document.meta.cursorMetadata

    /** Load the next page, or return null on the last one. */
    public suspend fun next(): CursorPage? = follow("next")

    /** Load the previous page, or return null on the first one. */
    public suspend fun previous(): CursorPage? = follow("prev")

    private suspend fun follow(direction: String): CursorPage? {
        val link = document.links[direction]?.href ?: return null
        val address = client.resolve(link, document.requestUrl)
        return CursorPage(client, client.fetchPage(address.toString()))
    }
}

/** Load one page that can navigate to its neighbours. */
public suspend fun JsonApiClient.cursorPage(path: String, build: Query.() -> Unit = {}): CursorPage =
    CursorPage(this, get(path, build))

/** Collect pages forwards from the first one, like [pages]. */
public fun JsonApiClient.cursorPages(path: String, build: Query.() -> Unit = {}): Flow<CursorPage> =
    pages(path, build).map { CursorPage(this@cursorPages, it) }
