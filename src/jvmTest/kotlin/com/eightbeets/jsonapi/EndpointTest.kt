package com.eightbeets.jsonapi

import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import kotlin.test.*

class EndpointTest {
    @Serializable
    private data class Post(
        val title: String,
        val visible: Boolean = true,
        @SerialName("sub-title") val subtitle: String? = null,
    )

    private val row = """{"type":"posts","id":"a b","attributes":{"title":"First"}}"""

    private fun scenario(handler: MockRequestHandler, test: suspend Endpoint<Post>.() -> Unit) = runTest {
        MockEngine(handler).use { engine ->
            JsonApiClient("https://example.org/api") {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
            }.use {
                it.endpoint<Post>("posts").test()
            }
        }
    }

    @Test
    fun findEncodesIdsAndCombinesTypedAndRawQueries() = scenario({ request ->
        assertEquals("/api/posts/a%20b", request.url.encodedPath)
        assertEquals("title,visible", request.url.parameters["fields[posts]"])
        assertEquals("author", request.url.parameters["include"])
        respond("""{"data":$row}""")
    }) {
        val post = find("a b") {
            fields(Post::title, Post::visible)
            query { include("author") }
        }
        assertEquals(Post("First"), post.attributes)
    }

    @Test
    fun listIsColdAndFollowsTheServerCursor() = runTest {
        var calls = 0
        MockEngine { request ->
            if (++calls == 1) {
                assertEquals("-visible,title", request.url.parameters["sort"])
                respond("""{"data":[$row],"links":{"next":"?cursor=end"}}""")
            } else {
                assertNull(request.url.parameters["sort"])
                assertEquals("end", request.url.parameters["cursor"])
                respond("""{"data":[]}""")
            }
        }.use { engine ->
            JsonApiClient("https://example.org/api") {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
            }.use {
                val rows = it.endpoint<Post>("users/1/articles", "posts").list {
                    sort(Post::visible, Direction.Descending)
                    sort(Post::title)
                }
                assertEquals(0, calls)
                assertEquals(listOf("First"), rows.map { it.attributes.title }.toList())
                assertEquals(2, calls)
            }
        }
    }

    @Test
    fun partialWriteDistinguishesFalseNullAndOmission() = scenario({ request ->
        assertEquals(HttpMethod.Patch, request.method)
        assertEquals("/api/posts/a%20b", request.url.encodedPath)
        val sent = json.parseToJsonElement(request.body.toByteArray().decodeToString())
        assertEquals(
            json.parseToJsonElement(
                """{"data":{"type":"posts","id":"a b","attributes":{"visible":false,"sub-title":null}}}""",
            ),
            sent,
        )
        respond("""{"data":$row}""")
    }) {
        val result = patch("a b") {
            field(Post::visible) set false
            field(Post::subtitle, "sub-title").clear()
        }
        assertIs<ApiResult.Ok>(result)
    }

    @Test
    fun createAndDeleteUseTheRightPathsAndKeepHttpOutcomes() = scenario({ request ->
        when (request.method) {
            HttpMethod.Post -> {
                assertEquals("/api/posts", request.url.encodedPath)
                val sent = json.parseToJsonElement(request.body.toByteArray().decodeToString())
                assertEquals(
                    json.parseToJsonElement("""{"data":{"type":"posts","attributes":{"title":"First"}}}"""),
                    sent,
                )
                respond("""{"data":$row}""", HttpStatusCode.Created)
            }

            HttpMethod.Delete -> {
                assertEquals("/api/posts/1", request.url.encodedPath)
                respond("", HttpStatusCode.NoContent)
            }

            else -> fail()
        }
    }) {
        assertIs<ApiResult.Created>(create(Post("First")))
        assertSame(ApiResult.NoContent, delete("1"))
    }

    @Test
    fun rejectsInvalidTargetsAndEmptyOrUnknownChangesBeforeSending() = scenario({ fail() }) {
        for (id in listOf("", "..", "a/b", "%2F")) assertFailsWith<IllegalArgumentException> { find(id) }
        assertFailsWith<IllegalArgumentException> { patch("1") {} }
        assertFailsWith<IllegalArgumentException> { patch("1") { field(Post::title, "visible") set "bad" } }
        assertFailsWith<IllegalArgumentException> { patch("1") { field(Post::title, "unknown") set "bad" } }
    }

    @Test
    fun rejectsUnexpectedIdentityAndCardinality() = scenario({ respond("""{"data":$row}""") }) {
        assertFailsWith<IllegalArgumentException> { find("other") }
        assertFailsWith<IllegalArgumentException> { list().toList() }
        assertFailsWith<IllegalArgumentException> { patch("other") { field(Post::title) set "Changed" } }
    }

    @Test
    fun oneElementArrayIsNotASingleResource() = scenario({ respond("""{"data":[$row]}""") }) {
        assertFailsWith<IllegalArgumentException> { find("a b") }
    }

    @Test
    fun rejectsWrongCreatedType() = scenario({
        respond("""{"data":{"type":"reviews","id":"1"}}""", HttpStatusCode.Created)
    }) {
        assertFailsWith<IllegalArgumentException> { create(Post("First")) }
    }

    @Test
    fun writeOutcomesMayLackARepresentation() = scenario({ request ->
        if (request.method == HttpMethod.Post) {
            respond("", HttpStatusCode.Accepted)
        } else {
            respond("""{"meta":{"changed":true}}""")
        }
    }) {
        assertIs<ApiResult.Accepted>(create(Post("First")))
        assertIs<ApiResult.Ok>(patch("1") { field(Post::title) set "Changed" })
    }
}
