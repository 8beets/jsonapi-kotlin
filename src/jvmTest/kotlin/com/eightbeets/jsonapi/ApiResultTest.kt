package com.eightbeets.jsonapi

import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ApiResultTest {
    private val item = Resource("items", "1")
    private val body = """{"data":{"type":"items","id":"1","links":{"self":"/items/1"}}}"""

    private suspend fun response(
        status: HttpStatusCode,
        content: String,
        location: String = "/items/1",
        check: suspend JsonApiClient.() -> Unit,
    ) {
        MockEngine {
            respond(
                content,
                status,
                headers {
                    append(HttpHeaders.ContentType, "application/vnd.api+json")
                    append(HttpHeaders.Location, location)
                },
            )
        }.use { engine ->
            JsonApiClient("https://example.org") {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
                validation =
                    Validation.Strict
            }.use { it.check() }
        }
    }

    @Test
    fun completedAndPendingWritesRetainTheirLocation() = runTest {
        response(HttpStatusCode.Created, body) {
            val result = assertIs<ApiResult.Created>(writeResult(HttpMethod.Post, "items", item))
            assertEquals("/items/1", result.location)
            assertEquals("1", result.documentOrThrow()?.single()?.id)
        }
        for (content in listOf("", body)) {
            response(HttpStatusCode.Accepted, content, "/jobs/1") {
                val result = assertIs<ApiResult.Accepted>(writeResult(HttpMethod.Post, "items", item))
                assertEquals("/jobs/1", result.location)
                assertEquals(content.isEmpty(), result.documentOrThrow() == null)
                assertEquals(content.isEmpty(), write(HttpMethod.Post, "items", item) == null)
            }
        }
        response(HttpStatusCode.NoContent, "") {
            assertSame(ApiResult.NoContent, writeResult(HttpMethod.Delete, "items/1"))
        }
    }

    @Test
    fun errorResultsKeepLegacyExceptionAndRejectInvalidEnvelopes() = runTest {
        response(HttpStatusCode.Conflict, """{"errors":[{"code":"taken"}]}""") {
            val result = assertIs<ApiResult.Failure>(getResult("items"))
            assertEquals("taken", result.error.code)
            assertSame(result.error, assertFailsWith<ApiException> { result.documentOrThrow() })
        }
        for (bad in listOf(body, """{"errors":[{}]}""", """{"errors":[],"data":null}""")) {
            response(HttpStatusCode.BadRequest, bad) {
                assertFailsWith<IllegalArgumentException> { getResult("items") }
            }
        }
    }

    @Test
    fun strictTransportChecksIdentityAndCardinality() = runTest {
        response(HttpStatusCode.Created, body, "/wrong") {
            assertFailsWith<IllegalArgumentException> { write(HttpMethod.Post, "items", item) }
        }
        response(HttpStatusCode.OK, body) {
            assertFailsWith<IllegalArgumentException> { updateToMany("r", HttpMethod.Patch, emptyList()) }
            assertEquals("1", write(HttpMethod.Patch, "items/1", item)?.single()?.id)
            for (other in listOf(Resource("items", "2"), Resource("other", "1"))) {
                assertFailsWith<IllegalArgumentException> { write(HttpMethod.Patch, "items/1", other) }
            }
        }
        response(HttpStatusCode.OK, """{"data":[]}""") {
            assertFailsWith<IllegalArgumentException> { write(HttpMethod.Patch, "items/1", item) }
            assertFailsWith<IllegalArgumentException> { replaceToOne("r", null) }
        }
        response(HttpStatusCode.OK, """{"data":{"type":"items","lid":"new"}}""") {
            assertFailsWith<IllegalArgumentException> { get("items/1") }
        }
    }

    @Test
    fun negotiatedExtensionMaySupplyTheEnvelope() = runTest {
        MockEngine {
            respond(
                """{"demo:result":{"demo:note":true}}""",
                headers = headersOf(HttpHeaders.ContentType, "application/vnd.api+json; ext=\"urn:demo\""),
            )
        }.use { engine ->
            JsonApiClient("https://example.org") {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
                negotiation =
                    Negotiation(setOf("urn:demo"))
                validation = Validation.Strict
            }.use {
                val doc = it.get("items")
                assertNotNull(doc.extendedDocument)
                assertEquals(doc.extensions["demo:result"], doc.extendedDocument?.get("demo:result"))
            }
        }
    }
}
