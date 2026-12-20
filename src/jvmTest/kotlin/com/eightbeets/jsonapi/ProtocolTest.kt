package com.eightbeets.jsonapi

import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

private const val ROOT = "https://example.org/api/v1"
private const val MEDIA = "application/vnd.api+json"

class ProtocolTest {
    @Test
    fun relativeLinksCannotEscapeTheDeployment() = runTest {
        MockEngine { request ->
            assertEquals("$ROOT/posts?after=1", request.url.toString())
            respond("""{"data":[]}""")
        }.use { engine ->
            JsonApiClient(ROOT) {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
            }.use { client ->
                client.page("?after=1", "$ROOT/posts?old")
                client.page("posts?after=1")
                client.page("/api/v1/posts?after=1")
                for (bad in listOf("//other.net/x", "/other", "../private", "%2e%2e/private", "http://other.net/x")) {
                    assertFailsWith<IllegalArgumentException>(bad) { client.page(bad) }
                }
            }
        }
    }

    @Test
    fun strictTransportAndWriteContracts() = runTest {
        val alternate = Negotiation(setOf("urn:other"))
        val options = Negotiation(alternatives = listOf(Negotiation.Preference(alternate, 50)))
        assertFailsWith<IllegalArgumentException> { Negotiation.Preference(alternate, 1000) }
        assertFailsWith<IllegalArgumentException> { Negotiation.Preference(alternate, 0) }
        MockEngine { request ->
            assertEquals("""$MEDIA, $MEDIA; ext="urn:other";q=0.050""", request.headers[HttpHeaders.Accept])
            when (request.url.encodedPath.substringAfterLast('/')) {
                "other" -> respond(
                    """{"data":null,"other:total":3}""",
                    headers = headersOf(HttpHeaders.ContentType, "$MEDIA; ext=\"urn:other\""),
                )

                "wrong" -> respond("{}", headers = headersOf(HttpHeaders.ContentType, "application/json"))

                "absent" -> respond("{}")

                "error" -> respond(
                    """{"errors":[{"detail":"Bad"}],"meta":{"n":1},"links":{"help":"/help"},
                    "jsonapi":{"version":"1.1"}}""",
                    HttpStatusCode.BadRequest,
                )

                else -> respond("", HttpStatusCode.NoContent)
            }
        }.use { engine ->
            JsonApiClient(ROOT) {
                auth = BearerAuth("t")
                language = "en"
                this.engine = engine
                negotiation = options
                validation =
                    Validation.Strict
            }.use { client ->
                assertEquals("3", client.get("other").extensions["other:total"].toString())
                for (path in listOf("wrong", "absent", "empty")) {
                    assertFailsWith<IllegalArgumentException> { client.get(path) }
                }
                val failure = assertFailsWith<ApiException> { client.get("error") }
                assertEquals(failure.errors, failure.document.errors)
                assertEquals("1", failure.document.meta?.get("n").toString())
                assertEquals("/help", failure.document.links["help"]?.href)
                assertEquals("1.1", failure.document.jsonapi?.version)
                assertEquals(emptyList(), ApiException(400, emptyList(), null).document.errors)
                client.write(HttpMethod.Post, "rows", Resource("rows"))
                client.write(HttpMethod.Patch, "rows/1", Resource("rows", "1"))
                client.write(HttpMethod.Delete, "rows/1")
                assertFailsWith<IllegalArgumentException> { client.write(HttpMethod.Patch, "rows/1") }
                assertFailsWith<IllegalArgumentException> { client.write(HttpMethod.Patch, "rows/1", Resource("rows")) }
                client.replaceToOne("r", null)
                client.replaceToOne("r", ResourceIdentifier("rows", "1"))
                client.updateToMany("r", HttpMethod.Patch, emptyList())
            }
            JsonApiClient(ROOT) {
                auth = BearerAuth("t")
                language = "en"
                this.engine = engine
                negotiation = options
            }.use { client ->
                assertEquals("3", client.get("other").extensions["other:total"].toString())
            }
        }
    }
}
