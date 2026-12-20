package com.eightbeets.jsonapi

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/** The URI of the JSON:API cursor pagination profile. */
const val CURSOR_PROFILE = "https://jsonapi.org/profiles/ethanresnick/cursor-pagination/"

/** Ask for at most [value] resources per page. */
fun Query.size(value: Int) {
    require(value > 0) { "Page size must be positive" }
    page("size", value.toString())
}

/** Start after [cursor], a raw opaque value. Combine with [before] for a range if the server supports it. */
fun Query.after(cursor: String) = page("after", cursor)

/** End before [cursor], a raw opaque value. */
fun Query.before(cursor: String) = page("before", cursor)

/**
 * An approximate collection size.
 *
 * @property bestGuess the estimate, if the server gave one
 */
@Serializable
data class EstimatedTotal(val bestGuess: Long? = null)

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
data class CursorMetadata(
    val total: Long? = null,
    val estimatedTotal: EstimatedTotal? = null,
    val rangeTruncated: Boolean = false,
    val cursor: String? = null,
    val maxSize: Int? = null,
)

/** Optional profile metadata on documents, resources, linkage, relationships and errors. */
val JsonObject.cursorMetadata: CursorMetadata?
    get() = get("page")?.let { json.decodeFromJsonElement<CursorMetadata>(it) }

/** The position to pass to [after] or [before]. */
val Resource.cursor: String? get() = meta?.cursorMetadata?.cursor

/** Request problems defined by the cursor pagination profile. */
enum class CursorProblem {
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
val ApiError.cursorProblem: CursorProblem?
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
class CursorPage internal constructor(private val client: JsonApiClient, val document: Document) {
    /** The primary resources on this page. */
    val resources: List<Resource> get() = document.resources

    /** Totals and other page metadata, if the server sent any. */
    val metadata: CursorMetadata? get() = document.meta.cursorMetadata

    /** Load the next page, or return null on the last one. */
    suspend fun next(): CursorPage? = follow("next")

    /** Load the previous page, or return null on the first one. */
    suspend fun previous(): CursorPage? = follow("prev")

    private suspend fun follow(direction: String): CursorPage? {
        val link = document.links[direction]?.href ?: return null
        val address = client.resolve(link, document.requestUrl)
        return CursorPage(client, client.fetchPage(address.toString()))
    }
}

/** Load one page that can navigate to its neighbours. */
suspend fun JsonApiClient.cursorPage(path: String, build: Query.() -> Unit = {}): CursorPage =
    CursorPage(this, get(path, build))

/** Collect pages forwards from the first one, like [pages]. */
fun JsonApiClient.cursorPages(path: String, build: Query.() -> Unit = {}): Flow<CursorPage> =
    pages(path, build).map { CursorPage(this@cursorPages, it) }
