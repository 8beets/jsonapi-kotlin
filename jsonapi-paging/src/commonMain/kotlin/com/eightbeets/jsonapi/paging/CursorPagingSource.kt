package com.eightbeets.jsonapi.paging

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.eightbeets.jsonapi.DecodedResource
import com.eightbeets.jsonapi.Document
import com.eightbeets.jsonapi.JsonApiClient
import com.eightbeets.jsonapi.JsonApiProtocolException
import com.eightbeets.jsonapi.Links
import com.eightbeets.jsonapi.Query
import com.eightbeets.jsonapi.Resource
import com.eightbeets.jsonapi.ResourceType
import com.eightbeets.jsonapi.decode
import com.eightbeets.jsonapi.query
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Load the resources of a paginated collection into an AndroidX `Pager`.
 *
 * Paging follows the server's `next` and `prev` links, so ask for a page size with `size(…)` in [build]. The sizes in
 * `PagingConfig` are not sent. A refresh starts again from the first request.
 * Failures, including HTTP errors, become Paging load errors that can be retried.
 *
 * Return a new source each time `Pager` asks for one.
 */
public fun <T> JsonApiClient.pagingSource(
    path: String,
    type: ResourceType<T>,
    build: Query.() -> Unit = {},
): PagingSource<String, DecodedResource<T>> = pagingSource(path, query(build)) { page ->
    page.resources.map { it.decodeFromServer(type) }
}

/**
 * Load a paginated collection and choose the items of each page, for example to combine resources with the ones in
 * `included`. Return `listOf(page)` to keep pages whole. Otherwise it works like the overload for a [ResourceType].
 *
 * @param query the parameters of the first request. Later ones come from the server's links
 * @param items turns a page into the items to present, which may be none
 */
public fun <R : Any> JsonApiClient.pagingSource(
    path: String,
    query: Map<String, String> = emptyMap(),
    items: (Document) -> List<R>,
): PagingSource<String, R> = CursorPagingSource(this, path, query, items)

/** A resource that does not match its declared type is the server's fault, not the caller's. */
private fun <T> Resource.decodeFromServer(type: ResourceType<T>): DecodedResource<T> = try {
    decode(type)
} catch (e: IllegalArgumentException) {
    throw JsonApiProtocolException(e.message ?: "Invalid JSON:API resource", e)
}

/** Keys are links from the server. A null key stands for the first request. */
private class CursorPagingSource<R : Any>(
    private val client: JsonApiClient,
    private val path: String,
    private val query: Map<String, String>,
    private val items: (Document) -> List<R>,
) : PagingSource<String, R>() {
    // Paging can append and prepend at the same time, so each direction keeps its own record.
    private val next = LinkTrail("next")
    private val previous = LinkTrail("prev")

    override fun getRefreshKey(state: PagingState<String, R>): String? = null

    // Ktor reports a failed fetch in JavaScript as an Error, which is not an Exception.
    @Suppress("TooGenericExceptionCaught")
    override suspend fun load(params: LoadParams<String>): LoadResult<String, R> = try {
        val page = params.key?.let { client.page(it, relativeTo = path) } ?: client.get(path, query)
        if (params !is LoadParams.Prepend) next.record(params.key, page.links)
        if (params !is LoadParams.Append) previous.record(params.key, page.links)
        LoadResult.Page(items(page), prevKey = previous.link(page.links), nextKey = next.link(page.links))
    } catch (failure: Throwable) {
        // Rethrow only when Paging itself cancelled this load.
        currentCoroutineContext().ensureActive()
        LoadResult.Error(failure)
    }
}

/**
 * Detects servers whose links lead back to a page already seen in the same direction, which would never end.
 * Loading one page again is fine, because Paging does that after dropping it.
 */
private class LinkTrail(private val name: String) {
    private val origins = mutableMapOf<String, String>()

    fun link(links: Links): String? = links[name]?.href

    fun record(key: String?, links: Links) {
        val link = link(links) ?: return
        val origin = key.orEmpty()
        if (link == key || origins.getOrPut(link) { origin } != origin) {
            throw JsonApiProtocolException("Repeated JSON:API pagination cursor")
        }
    }
}
