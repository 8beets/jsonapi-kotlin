package com.eightbeets.jsonapi

import io.ktor.client.engine.mock.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class CursorPageTest {
    private val root = "https://reader.example/api/v1"
    private fun fixture(name: String) = checkNotNull(javaClass.getResource("/$name.json")).readText()

    @Test
    fun pagesNavigateInBothDirectionsAndStopAtBoundaries() = runTest {
        var requests = 0
        MockEngine { request ->
            requests++
            val after = request.url.parameters["page[after]"]
            respond(fixture(if (after == null) "items" else "items-next"))
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth("secret")
                language = "en"
                this.engine = engine
            }.use { client ->
                val first = client.cursorPage("items") {
                    size(1)
                    include("article")
                }
                assertNull(first.previous())
                assertNull(first.metadata)
                val link = assertNotNull(first.document.links["next"]?.href)
                val boundary = io.ktor.http.Url(link).parameters["page[after]"]
                assertEquals(assertNotNull(boundary), first.resources.single().cursor)
                assertNull(Resource("items", "i").cursor)
                assertEquals(1, requests)
                val second = assertNotNull(first.next())
                assertNotEquals(first.document.single().id, second.document.single().id)
                assertNull(second.next())
                assertEquals(first.resources, second.previous()?.resources)
                assertEquals(3, requests)
                val pages = client.cursorPages("items") { size(1) }
                assertEquals(first.resources, pages.first().resources)
                assertEquals(4, requests)
                assertEquals(first.resources, client.cursorPage("items").resources)
                assertEquals(
                    listOf(first.resources, second.resources),
                    client.cursorPages("items").toList().map {
                        it.resources
                    },
                )
            }
        }
    }

    @Test
    fun rangeBoundsAreOpaqueAndEstimatesAreSeparateFromTotals() = runTest {
        val raw = "a+/= %?&"
        MockEngine { request ->
            val query = request.url.parameters
            assertEquals("3", query["page[size]"])
            assertEquals(raw, query["page[after]"])
            assertEquals("end", query["page[before]"])
            respond(
                """{"data":[{"type":"items","id":"a","meta":{"page":{"cursor":"$raw"}}}],
              "meta":{"page":{"total":3000000000,"estimatedTotal":{"bestGuess":4000000000},"rangeTruncated":true}},
              "links":{"next":{"href":"https://other.example/items"}}}""",
            )
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth("secret")
                language = "en"
                this.engine = engine
            }.use { client ->
                val page = client.cursorPage("items") {
                    size(3)
                    after(raw)
                    before("end")
                }
                val meta = assertNotNull(page.metadata)
                assertTrue(meta.rangeTruncated)
                assertEquals(3000000000L, meta.total)
                assertEquals(4000000000L, meta.estimatedTotal?.bestGuess)
                assertEquals(raw, page.resources.single().cursor)
                assertFailsWith<IllegalArgumentException> { page.next() }
            }
        }
        assertFailsWith<IllegalArgumentException> { query { size(0) } }
        assertEquals(EstimatedTotal(), json.decodeFromString<EstimatedTotal>("{}"))
        assertEquals(CursorMetadata(), json.decodeFromString<CursorMetadata>("{}"))
    }

    @Test
    fun errorsUseProfileLinksOrTheRequestParameter() {
        fun issue(type: String, meta: JsonObject? = null) =
            ApiError(links = mapOf("type" to Link(CURSOR_PROFILE + type)), meta = meta)
        assertEquals(CursorProblem.UnsupportedSort, issue("unsupported-sort").cursorProblem)
        assertEquals(CursorProblem.RangeNotSupported, issue("range-pagination-not-supported").cursorProblem)
        val large = issue("max-size-exceeded", json.parseToJsonElement("""{"page":{"maxSize":50}}""").jsonObject)
        assertEquals(CursorProblem.MaxSizeExceeded, large.cursorProblem)
        assertEquals(50, large.meta?.cursorMetadata?.maxSize)
        assertNull(ApiError(code = "RANGE_PAGINATION_NOT_SUPPORTED").cursorProblem)
        assertEquals(
            CursorProblem.InvalidParameter,
            ApiError(source = ErrorSource(parameter = "page[after]")).cursorProblem,
        )
        assertNull(ApiError().cursorProblem)
    }
}
