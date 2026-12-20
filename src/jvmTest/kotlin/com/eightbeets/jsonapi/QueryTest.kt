package com.eightbeets.jsonapi

import io.ktor.client.engine.mock.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import kotlin.test.*

@Serializable
private data class Article(val title: String, val views: Int = 0)

class QueryTest {
    private val root = "https://example.org/api/v1"
    private val articles = ResourceType("articles", Article.serializer())

    @Test
    fun fieldsAndFiltersAreEncodedOnce() = runTest {
        MockEngine { request ->
            val parameters = request.url.parameters
            assertEquals("a+b & tea", parameters["filter[q]"])
            assertEquals("author,comments.author", parameters["include"])
            assertEquals("title,views", parameters["fields[articles]"])
            assertEquals("", parameters["fields[people]"])
            assertEquals("-views,author.name", parameters["sort"])
            assertEquals("20", parameters["page[size]"])
            respond("""{"data":[]}""")
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
            }.use { client ->
                client.get("items") {
                    filter("q", "a+b & tea")
                    include("author")
                    include("comments.author", "author")
                    fields("articles", Article::title, Article::views)
                    fields("people")
                    sort("views", Direction.Descending)
                    sort("author.name")
                    page("size", "20")
                }
            }
        }
        assertFailsWith<IllegalArgumentException> { query { sort("author..name") } }
        assertFailsWith<IllegalArgumentException> { query { filter("bad][key", "") } }
        assertFailsWith<IllegalArgumentException> { query { include("a,b") } }
    }

    @Test
    fun typedFlowIsColdAndFollowsQueryOnlyLinksWithoutReapplyingFilters() = runTest {
        var requests = 0
        MockEngine { request ->
            requests++
            assertEquals("/api/v1/items", request.url.encodedPath)
            val second = request.url.parameters["cursor"] != null
            if (second) assertNull(request.url.parameters["filter[q]"])
            val next = if (second) "null" else "\"?cursor=abc\""
            val id = if (second) "2" else "1"
            respond(
                """{"data":[{"type":"articles","id":"$id","attributes":{"title":"Tea","extra":1}}],
              "links":{"next":$next}}""",
            )
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
            }.use { client ->
                val rows = client.resources("items", articles) { filter("q", "tea") }
                assertEquals(0, requests)
                assertEquals(Article("Tea"), rows.first().attributes)
                assertEquals(1, requests)
                assertEquals(listOf("1", "2"), rows.toList().map { it.resource.requiredId })
                assertEquals(3, requests)
                rows.collect { kotlinx.coroutines.yield() }
                assertEquals(Article("Tea"), client.resources("items", articles).first().attributes)
            }
        }
        val invalid = Resource("articles")
        assertFailsWith<IllegalArgumentException> { invalid.decode(ResourceType("people", Article.serializer())) }
        assertFailsWith<SerializationException> { invalid.decode(articles) }
    }

    @Test
    fun cyclesAndUntrustedLinksStopBeforeSecondRequest() = runTest {
        for (next in listOf("$root/items", "https://outside.example/items")) {
            var requests = 0
            MockEngine {
                check(++requests == 1)
                respond("""{"data":[],"links":{"next":"$next"}}""")
            }.use { engine ->
                JsonApiClient(root) {
                    auth = BearerAuth("token")
                    language = "en"
                    this.engine = engine
                }.use { client ->
                    if (next.startsWith(root)) {
                        assertFailsWith<JsonApiProtocolException> { client.pages("items").toList() }
                    } else {
                        assertFailsWith<IllegalArgumentException> { client.pages("items").toList() }
                    }
                    assertEquals(1, requests)
                }
            }
        }
    }
}
