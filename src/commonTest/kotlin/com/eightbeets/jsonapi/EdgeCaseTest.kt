package com.eightbeets.jsonapi

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

private const val API = "https://api.example/v1"
private const val MEDIA = "application/vnd.api+json"
private const val ITEM = """{"data":{"type":"items","id":"1","links":{"self":"$API/items/1"}}}"""

/** Responses that look plausible but break the rules a strict client checks, and the paths around them. */
class EdgeCaseTest {
    private fun headers(vararg extra: Pair<String, String>) = headersOf(
        *(listOf(HttpHeaders.ContentType to MEDIA) + extra).map {
            it.first to listOf(it.second)
        }.toTypedArray(),
    )

    private fun withClient(
        handler: MockRequestHandler,
        configure: JsonApiConfig.() -> Unit = {},
        test: suspend JsonApiClient.() -> Unit,
    ): TestResult = runTest {
        MockEngine(handler).use { mock ->
            JsonApiClient(API) {
                engine = mock
                retries = 0
                configure()
            }.use { it.test() }
        }
    }

    private val strict: JsonApiConfig.() -> Unit = { validation = Validation.Strict }

    private val item = Resource("items", "1")

    @Test
    fun createdLocationMustMatchTheSelfLink(): TestResult = withClient(
        { respond(ITEM, HttpStatusCode.Created, headers(HttpHeaders.Location to "$API/items/2")) },
        strict,
    ) {
        assertFailsWith<JsonApiProtocolException> { writeResult(HttpMethod.Post, "items", Resource("items")) }
    }

    @Test
    fun createdWithoutLocationIsAccepted(): TestResult = withClient(
        { respond(ITEM, HttpStatusCode.Created, headers()) },
        strict,
    ) {
        val created = assertIs<ApiResult.Created>(writeResult(HttpMethod.Post, "items", Resource("items")))
        assertNull(created.location)
    }

    @Test
    fun patchResponseMustDescribeTheSameResource(): TestResult = withClient(
        { respond("""{"data":{"type":"items","id":"2"}}""", headers = headers()) },
        strict,
    ) {
        assertFailsWith<JsonApiProtocolException> { writeResult(HttpMethod.Patch, "items/1", item) }
    }

    @Test
    fun patchResponseMustNotBeACollection(): TestResult = withClient(
        { respond("""{"data":[]}""", headers = headers()) },
        strict,
    ) {
        assertFailsWith<JsonApiProtocolException> { writeResult(HttpMethod.Patch, "items/1", item) }
    }

    @Test
    fun relationshipResponsesMustKeepTheirCardinality(): TestResult = withClient(
        { respond("""{"data":{"type":"tags","id":"1"}}""", headers = headers()) },
        strict,
    ) {
        assertFailsWith<JsonApiProtocolException> {
            updateToMany("items/1/relationships/tags", HttpMethod.Post, listOf(ResourceIdentifier("tags", "1")))
        }
    }

    @Test
    fun rejectedCredentialWithoutRefreshReturnsTheFailure(): TestResult {
        var calls = 0
        return withClient(
            {
                calls++
                respond("", HttpStatusCode.Unauthorized)
            },
            {
                auth = BearerAuth({ "token" })
                cache { entries = 4 }
            },
        ) {
            assertEquals(401, assertIs<ApiResult.Failure>(getResult("items")).error.status)
            assertEquals(1, calls)
        }
    }

    @Test
    fun blankCredentialsAreRefusedBeforeSending(): TestResult = withClient(
        { error("No request should be sent") },
        { auth = BearerAuth({ " " }) },
    ) {
        assertFailsWith<IllegalArgumentException> { get("items") }
    }

    @Test
    fun unsolicitedNotModifiedIsAProtocolError(): TestResult = withClient(
        { respond("", HttpStatusCode.NotModified) },
    ) {
        assertFailsWith<JsonApiProtocolException> { get("items") }
    }

    @Test
    fun malformedEntityTagsAreNotKept(): TestResult = withClient(
        { respond(ITEM, headers = headers(HttpHeaders.ETag to "unquoted")) },
    ) {
        assertNull(assertIs<Conditional.Modified<Document>>(getIfChanged("items/1")).etag)
    }

    @Test
    fun extendedDocumentsDecodeWithoutValidation(): TestResult = withClient(
        {
            respond(
                """{"data":null,"demo:result":1}""",
                headers = headersOf(HttpHeaders.ContentType, """$MEDIA; ext="urn:demo""""),
            )
        },
        { negotiation = Negotiation(setOf("urn:demo")) },
    ) {
        assertEquals(JsonObject(mapOf("demo:result" to JsonPrimitive(1))), get("items").extensions)
    }

    @Test
    fun aSingleTimeoutCanBeSet(): TestResult = withClient(
        { respond(ITEM, headers = headers()) },
        { timeouts { connect = 5.seconds } },
    ) {
        assertEquals("1", get("items/1").single().id)
    }

    @Test
    fun writesInvalidateParentAndChildPaths(): TestResult {
        val validators = mutableMapOf<String, String?>()
        return withClient(
            {
                if (it.method == HttpMethod.Delete) {
                    respond("", HttpStatusCode.NoContent)
                } else {
                    validators[it.url.encodedPath.removePrefix("/v1/")] = it.headers[HttpHeaders.IfNoneMatch]
                    respond(ITEM, headers = headers(HttpHeaders.ETag to "\"v1\""))
                }
            },
            { cache { entries = 8 } },
        ) {
            val paths = listOf("items", "items/1", "items/1/tags", "items/10", "people")
            paths.forEach { get(it) }
            write(HttpMethod.Delete, "items/1")
            paths.forEach { get(it) }
            // The collection, the resource and its children are dropped; siblings and other paths keep their copy.
            val expected = mapOf(
                "items" to null,
                "items/1" to null,
                "items/1/tags" to null,
                "items/10" to "\"v1\"",
                "people" to "\"v1\"",
            )
            assertEquals(expected, validators)
        }
    }

    @Test
    fun endpointsRejectUnsafePathsAndIds(): TestResult = withClient({ error("No request should be sent") }) {
        listOf("items/", "items?x", "items#x", " ").forEach { path ->
            assertFailsWith<IllegalArgumentException>(path) { endpoint<Unit>(path, "items") }
        }
        val items = endpoint<Unit>("items")
        listOf("", ".", "..", "a/b", "a\\b", "a%2Fb").forEach { id ->
            assertFailsWith<IllegalArgumentException>(id) { items.find(id) }
        }
    }
}
