package com.eightbeets.jsonapi.paging

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingSource.LoadResult
import androidx.paging.testing.TestPager
import androidx.paging.testing.asSnapshot
import com.eightbeets.jsonapi.ApiException
import com.eightbeets.jsonapi.JsonApiClient
import com.eightbeets.jsonapi.JsonApiProtocolException
import com.eightbeets.jsonapi.query
import com.eightbeets.jsonapi.resourceType
import com.eightbeets.jsonapi.size
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val config = PagingConfig(pageSize = 1, initialLoadSize = 1, prefetchDistance = 1, enablePlaceholders = false)
private val articles = resourceType<JsonObject>("articles")

private fun MockRequestHandleScope.page(
    vararg ids: String,
    next: String? = null,
    prev: String? = null,
    type: String = "articles",
): HttpResponseData {
    fun link(value: String?) = if (value == null) "null" else "\"$value\""
    val rows = ids.joinToString(",") { """{"type":"$type","id":"$it","attributes":{"title":"Title $it"}}""" }
    return respond(
        """{"data":[$rows],"links":{"next":${link(next)},"prev":${link(prev)}}}""",
        headers = headersOf(HttpHeaders.ContentType, "application/vnd.api+json"),
    )
}

class CursorPagingSourceTest {
    private val requests = mutableListOf<String>()

    /** Serve pages by the value of `page[after]` or `page[before]`, or an empty string for the first page. */
    private fun withClient(
        serve: suspend MockRequestHandleScope.(String) -> HttpResponseData,
        test: suspend JsonApiClient.() -> Unit,
    ) = runTest {
        val engine = MockEngine { request ->
            requests += request.url.encodedQuery
            val parameters = request.url.parameters
            serve(parameters["page[after]"] ?: parameters["page[before]"].orEmpty())
        }
        engine.use { mock ->
            JsonApiClient("https://api.example/v1") {
                this.engine = mock
                retries = 0
            }.use { it.test() }
        }
    }

    private fun JsonApiClient.ids(): PagingSource<String, String> =
        pagingSource("articles") { page -> page.resources.map { it.id.orEmpty() } }

    private fun assertError(result: LoadResult<String, *>?): Throwable =
        assertIs<LoadResult.Error<String, *>>(result).throwable

    @Test
    fun followsLinksAndLeavesThePageSizeToTheQuery() = withClient({ cursor ->
        when (cursor) {
            "" -> page("1", "2", next = "/v1/articles?page[after]=b&page[size]=2")
            else -> page("3")
        }
    }) {
        val source = pagingSource("articles", articles) { size(2) }
        val pager = TestPager(config, source)
        val first = assertIs<LoadResult.Page<String, *>>(pager.refresh())
        assertNull(first.prevKey)
        val second = assertIs<LoadResult.Page<String, *>>(pager.append())
        assertNull(second.nextKey)
        assertNull(pager.append())
        assertEquals(listOf("page%5Bsize%5D=2", "page[after]=b&page[size]=2"), requests)
        val rows = pager.getPages().flatMap { it.data }
        assertEquals(listOf("1", "2", "3"), rows.map { it.resource.id })
        assertEquals(JsonPrimitive("Title 3"), rows.last().attributes["title"])
    }

    @Test
    fun pagerContinuesPastEmptyPages() = withClient({ cursor ->
        when (cursor) {
            "" -> page("1", next = "?page[after]=a")
            "a" -> page(next = "?page[after]=b")
            else -> page("2")
        }
    }) {
        assertEquals(listOf("1", "2"), Pager(config) { ids() }.flow.asSnapshot { scrollTo(1) })
    }

    @Test
    fun prependsWhenTheFirstRequestStartsInTheMiddle() = withClient({ cursor ->
        when (cursor) {
            "middle" -> page("2", prev = "?page[before]=first")
            else -> page("1")
        }
    }) {
        val source = pagingSource("articles", mapOf("page[after]" to "middle")) { it.resources }
        val pager = TestPager(config, source)
        pager.refresh()
        assertNull(pager.append())
        pager.prepend()
        assertNull(pager.prepend())
        assertEquals(listOf("1", "2"), pager.getPages().flatMap { it.data }.map { it.id })
    }

    @Test
    fun retryContinuesFromTheFailedPage() {
        var offline = true
        withClient({ cursor ->
            when {
                cursor.isEmpty() -> page("1", next = "?page[after]=a")
                offline -> respond("", HttpStatusCode.ServiceUnavailable)
                else -> page("2")
            }
        }) {
            val pager = TestPager(config, ids())
            pager.refresh()
            assertEquals(
                HttpStatusCode.ServiceUnavailable.value,
                assertIs<ApiException>(assertError(pager.append())).status,
            )
            offline = false
            assertIs<LoadResult.Page<String, String>>(pager.append())
            assertEquals(listOf("1", "2"), pager.getPages().flatMap { it.data })
        }
    }

    @Test
    fun platformErrorsAreLoadErrors() = withClient({ throw Error("Fail to fetch") }) {
        assertEquals("Fail to fetch", assertError(TestPager(config, ids()).refresh()).message)
    }

    @Test
    fun repeatedCursorsStopTheLoad() = withClient({ cursor ->
        when (cursor) {
            "" -> page("1", next = "?page[after]=a")
            "a" -> page("2", next = "?page[after]=b")
            else -> page("3", next = "?page[after]=a")
        }
    }) {
        val pager = TestPager(config, ids())
        pager.refresh()
        assertIs<LoadResult.Page<String, String>>(pager.append())
        assertIs<JsonApiProtocolException>(assertError(pager.append()))
    }

    @Test
    fun aPageLinkingToItselfStopsTheLoad() = withClient({ cursor ->
        if (cursor.isEmpty()) page("1", next = "?page[after]=a") else page("2", next = "?page[after]=a")
    }) {
        val pager = TestPager(config, ids())
        pager.refresh()
        assertIs<JsonApiProtocolException>(assertError(pager.append()))
    }

    @Test
    fun aDroppedPageCanBeLoadedAgain() = withClient({ cursor ->
        if (cursor == "a") page("2", next = "?page[after]=b", prev = "?page[before]=a") else page("1")
    }) {
        val source = ids()
        val append = PagingSource.LoadParams.Append("?page[after]=a", 1, false)
        val loaded = assertIs<LoadResult.Page<String, String>>(source.load(append))
        assertEquals("?page[before]=a", loaded.prevKey)
        assertEquals(loaded, source.load(append))
    }

    @Test
    fun resourcesOfAnotherTypeAreProtocolErrors() = withClient({ page("1", type = "people") }) {
        val source = pagingSource("articles", articles)
        assertIs<JsonApiProtocolException>(assertError(TestPager(config, source).refresh()))
    }

    @Test
    fun refreshStartsFromTheFirstRequest() = withClient({ cursor ->
        if (cursor.isEmpty()) page("1", next = "?page[after]=a") else page("2")
    }) {
        val pager = TestPager(config, ids())
        pager.refresh()
        pager.append()
        assertNull(ids().getRefreshKey(pager.getPagingState(anchorPosition = 1)))
    }

    @Test
    fun pagesCanStayWhole() = withClient({ page("1", "2") }) {
        val source = pagingSource("articles", query { size(2) }) { listOf(it) }
        val pager = TestPager(config, source)
        pager.refresh()
        assertEquals(2, pager.getPages().single().data.single().resources.size)
    }

    @Test
    fun cancellationIsNotALoadError() {
        val started = CompletableDeferred<Unit>()
        withClient({
            started.complete(Unit)
            awaitCancellation()
        }) {
            var cancelled = false
            coroutineScope {
                val load = launch {
                    assertFailsWith<CancellationException> { TestPager(config, ids()).refresh() }
                    cancelled = true
                }
                started.await()
                load.cancelAndJoin()
            }
            assertTrue(cancelled)
        }
    }
}
