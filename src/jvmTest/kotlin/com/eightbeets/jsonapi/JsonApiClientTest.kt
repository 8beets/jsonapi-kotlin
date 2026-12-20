package com.eightbeets.jsonapi

import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlinx.serialization.json.*
import kotlin.test.*

private const val BASE = "https://reader.example/api/v1"

class JsonApiClientTest {
    private fun fixture(name: String) = checkNotNull(javaClass.getResource("/$name.json")).readText()

    private fun testClient(handler: MockRequestHandler, test: suspend JsonApiClient.() -> Unit) = runTest {
        MockEngine(handler).use { engine ->
            JsonApiClient(BASE) {
                auth = BearerAuth("test-token")
                language = "ca"
                this.engine = engine
            }.use { it.test() }
        }
    }

    @Test
    fun compoundPages() = testClient({ request ->
        assertEquals(HttpMethod.Get, request.method)
        assertEquals("Bearer test-token", request.headers[HttpHeaders.Authorization])
        assertEquals("ca", request.headers[HttpHeaders.AcceptLanguage])
        assertEquals("application/vnd.api+json", request.headers[HttpHeaders.Accept])
        val query = request.url.parameters
        assertEquals("1", query["page[size]"])
        assertEquals("article,shares.author", query["include"])
        val cursor = query["page[after]"] ?: query["page[before]"]
        if (cursor != null) assertTrue(cursor.endsWith("="))
        respond(fixture(if ("page[after]" in query) "items-next" else "items"))
    }) {
        val first = get("items", mapOf("page[size]" to "1", "include" to "article,shares.author"))
        val item = first.resources.single()
        val share = assertNotNull(first.related(item, "shares").single())
        assertEquals("people", first.related(share, "author").single()?.type)
        val article = assertNotNull(first.related(item, "article").single())
        assertEquals("Café", article.attributes["title"]?.jsonPrimitive?.content)
        assertNotEquals(item.id, article.id)
        assertNotNull(first.meta["maxItemId"])
        val second = assertNotNull(page(first.links["next"]?.href))
        assertNotEquals(item.id, second.resources.single().id)
        assertNull(page(second.links["next"]?.href))
        assertEquals(item, page(second.links["prev"]?.href)?.resources?.single())
    }

    @Test
    fun sparseAndSingletonDocuments() = testClient({ respond(fixture(it.url.encodedPath.substringAfterLast('/'))) }) {
        val sparse = get("items-sparse")
        val item = sparse.resources.first()
        assertNull(sparse.related(item, "shares").single())
        assertEquals("shares", item.references("shares").single().type)
        val article = assertNotNull(sparse.related(item, "article").single())
        assertFalse("content" in article.attributes)
        val full = get("article").resources.single()
        assertEquals(article.id, full.id)
        assertEquals(JsonNull, full.attributes["content"])
        assertTrue(full.attributes.getValue("contentGz").jsonPrimitive.content.startsWith("1F8B"))
        assertEquals("accounts", get("me").resources.single().type)
        assertEquals("sidebars", get("sidebar").resources.single().type)
        val comments = get("comments")
        assertEquals("people", comments.related(comments.resources.single(), "author").single()?.type)
        assertEquals(JsonPrimitive(true), comments.meta["canComment"])
    }

    @Test
    fun actionsAndWrites() = testClient({ request ->
        when (request.method) {
            HttpMethod.Put, HttpMethod.Delete -> {
                assertNull(request.headers[HttpHeaders.ContentType])
                assertNull(request.body.contentType)
                assertTrue(request.body.toByteArray().isEmpty())
            }

            HttpMethod.Post -> {
                assertEquals("application/vnd.api+json", request.body.contentType.toString())
                assertEquals(
                    """{"data":{"type":"read-markers","attributes":{"stream":"all","upTo":"01"}}}""",
                    request.body.toByteArray().decodeToString(),
                )
            }

            else -> fail("Unexpected method")
        }
        respond("", HttpStatusCode.NoContent)
    }) {
        assertNull(write(HttpMethod.Put, "articles/01/read"))
        assertNull(write(HttpMethod.Delete, "articles/01/read"))
        write(
            HttpMethod.Post,
            "read-markers",
            Resource(
                "read-markers",
                attributes = buildJsonObject {
                    put("stream", "all")
                    put("upTo", "01")
                },
            ),
        )
    }

    @Test
    fun pageAfterMutationUsesGet() = testClient({ request ->
        if (request.url.encodedPath.endsWith("/read-markers")) {
            assertEquals(HttpMethod.Post, request.method)
            respond("""{"data":null,"links":{"next":"$BASE/items"}}""")
        } else {
            assertEquals(HttpMethod.Get, request.method)
            respond(fixture("items"))
        }
    }) {
        val result = assertNotNull(write(HttpMethod.Post, "read-markers", Resource("read-markers")))
        assertTrue(result.resources.isEmpty())
        assertEquals("items", page(result.links["next"]?.href)?.resources?.single()?.type)
    }

    @Test
    fun errorsRetainEveryIssue() = testClient({
        if (it.url.encodedPath.endsWith("/me")) {
            respond(fixture("unauthenticated"), HttpStatusCode.Unauthorized)
        } else {
            respond(fixture("validation"), HttpStatusCode.BadRequest)
        }
    }) {
        val auth = assertFailsWith<ApiException> { get("me") }
        assertEquals(401, auth.status)
        assertEquals("UNAUTHENTICATED", auth.code)
        val invalid = assertFailsWith<ApiException> { get("items") }
        assertEquals("VALIDATION_FAILED", invalid.code)
        assertEquals("Invalid request", invalid.errors.first().title)
        assertEquals("400", invalid.errors.first().status)
        assertEquals(
            listOf("filter[medium]", "page[size]"),
            invalid.errors.map {
                it.source?.parameter
            },
        )
    }

    @Test
    fun retryOnlyReadsAndKeepTheFinalStatus() {
        var attempts = 0
        testClient({
            attempts++
            respond("Gateway unavailable", HttpStatusCode.BadGateway)
        }) {
            val error = assertFailsWith<ApiException> { get("items") }
            assertEquals(502, error.status)
            assertTrue(error.errors.isEmpty())
            assertNull(error.code)
            assertEquals(3, attempts)
            assertFailsWith<ApiException> { write(HttpMethod.Post, "comments") }
            assertEquals(4, attempts)
        }
    }

    @Test
    fun redirectsAndRateLimitsGoBackToCaller() = testClient({
        if (it.url.encodedPath.endsWith("/items")) {
            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "$BASE/other"))
        } else {
            respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "30"))
        }
    }) {
        assertEquals(302, assertFailsWith<ApiException> { get("items") }.status)
        assertEquals(30L, assertFailsWith<ApiException> { get("other") }.retryAfterSeconds)
    }

    @Test
    fun rejectUntrustedLinksBeforeSending() = testClient({ fail("Unexpected request") }) {
        for (link in listOf(
            "https://other.example/api/v1/items", "http://reader.example/api/v1/items",
            "https://reader.example:444/api/v1/items", "https://reader.example/api/v10/items",
            "https://user@reader.example/api/v1/items", "$BASE/items#fragment",
            "$BASE/%2e/private", "$BASE/items%5cprivate", "$BASE/%252e%252e/private",
            "$BASE/../private", "$BASE/%2e%2e/private", "$BASE/items%2f..%2fprivate",
        )) {
            assertFailsWith<IllegalArgumentException>(link) { page(link) }
        }
    }

    @Test
    fun deploymentRequiresCleanHttpsRootBeforeOpeningDefaultEngine() {
        for (root in listOf(
            "http://reader.example",
            "https://user@reader.example",
            "$BASE?q=one",
            "$BASE#fragment",
        )) {
            assertFailsWith<IllegalArgumentException>(root) {
                JsonApiClient(root) {
                    auth = BearerAuth("token")
                    language =
                        "en"
                }
            }
        }
        JsonApiClient("$BASE/") {
            auth = BearerAuth("token")
            language = "en"
        }.close()
    }

    @Test
    fun readsRequireDocumentsAndWritesRejectReadMethods() = testClient({ request ->
        assertEquals(HttpMethod.Get, request.method)
        respond("", HttpStatusCode.NoContent)
    }) {
        assertFailsWith<IllegalArgumentException> { get("items") }
        assertFailsWith<IllegalArgumentException> { page("$BASE/items") }
        assertFailsWith<IllegalArgumentException> { write(HttpMethod.Get, "items") }
    }

    @Test
    fun retriesTransientReadFailuresButNeverReplaysWrites() {
        var attempts = 0
        testClient({ request ->
            attempts++
            if (request.method == HttpMethod.Post || attempts == 1) throw IOException("Disconnected")
            respond("""{"data":[]}""")
        }) {
            assertTrue(get("items").resources.isEmpty())
            assertEquals(2, attempts)
            assertFailsWith<IOException> { write(HttpMethod.Post, "comments") }
            assertEquals(3, attempts)
        }
    }

    @Test
    fun nonTransportFailuresPropagateWithoutRetries() {
        var attempts = 0
        testClient({
            attempts++
            throw IllegalStateException("Invalid configuration")
        }) {
            assertFailsWith<IllegalStateException> { get("items") }
            assertEquals(1, attempts)
        }
    }

    @Test
    fun statusAboveGatewayRetryRangeIsReturnedImmediately() {
        var attempts = 0
        testClient({
            attempts++
            respond("""{"errors":[{"code":"VERSION","title":"Unsupported"}]}""", HttpStatusCode.VersionNotSupported)
        }) {
            val error = assertFailsWith<ApiException> { get("items") }
            assertEquals(listOf(ApiError("VERSION", "Unsupported")), error.errors)
            assertEquals(1, attempts)
        }
    }

    @Test
    fun errorsWithoutUsableDetailsRetainHttpStatus() = testClient({ request ->
        val body = if (request.url.encodedPath.endsWith("/missing")) "{}" else """{"errors":"bad"}"""
        respond(body, HttpStatusCode.BadRequest, headersOf(HttpHeaders.RetryAfter, "invalid"))
    }) {
        for (path in listOf("missing", "malformed")) {
            val error = assertFailsWith<ApiException> { get(path) }
            assertEquals(400, error.status)
            assertNull(error.retryAfterSeconds)
            assertNull(error.code)
            assertTrue(error.errors.isEmpty())
        }
    }

    @Test
    fun writeOneRequiresExactlyOneResource() = testClient({ request ->
        when (request.method) {
            HttpMethod.Post -> respond("""{"data":{"type":"comments","id":"01"}}""")
            HttpMethod.Put -> respond("", HttpStatusCode.NoContent)
            else -> respond("""{"data":[]}""")
        }
    }) {
        val comment = Resource("comments")
        assertEquals("01", writeOne(HttpMethod.Post, "comments", comment).requiredId)
        assertFailsWith<IllegalArgumentException> { writeOne(HttpMethod.Put, "comments", comment) }
        assertFailsWith<NoSuchElementException> { writeOne(HttpMethod.Patch, "comments", comment) }
    }

    @Test
    fun objectCursorsFollowTheSameTrustRulesAsStrings() = testClient({ request ->
        assertEquals("reader.example", request.url.host)
        when (request.url.encodedPath) {
            "/api/v1/items" -> respond(
                """{"data":[],"links":{
              "next":{"href":"$BASE/items?after=abc","hreflang":"en"},
              "prev":{"href":"https://other.example/api/v1/items"}}}""",
            )

            else -> fail("Unexpected endpoint")
        }
    }) {
        val links = get("items").links
        assertEquals(listOf("en"), links["next"]?.hreflang)
        assertNotNull(page(links["next"]?.href))
        assertFailsWith<IllegalArgumentException> { page(links["prev"]?.href) }
    }

    @Test
    fun errorsNeedNeitherTitleNorCode() = testClient({
        respond(
            """{"errors":[
          {"id":"e","detail":"Missing title","source":{"pointer":"/data/attributes/title"},
           "links":{"about":{"href":"https://example.org/help"}},"meta":{"retry":false}},
          {"source":{"header":"Accept"}},{"title":"Another error"}]}""",
            HttpStatusCode.BadRequest,
        )
    }) {
        val failure = assertFailsWith<ApiException> { get("items") }
        assertNull(failure.code)
        val (first, second, third) = failure.errors
        assertEquals("e", first.id)
        assertNull(first.title)
        assertEquals("Missing title", first.detail)
        assertEquals("/data/attributes/title", first.source?.pointer)
        assertEquals("https://example.org/help", first.links["about"]?.href)
        assertEquals(JsonPrimitive(false), first.meta?.get("retry"))
        assertEquals(ErrorSource(header = "Accept"), second.source)
        assertEquals("Accept", second.source?.header)
        assertEquals(ErrorSource(), json.decodeFromString<ErrorSource>("{}"))
        assertEquals("Another error", third.title)
    }

    @Test
    fun relationshipWritesKeepCardinalityAndExplicitClears() = runTest {
        val writes = mutableListOf<Pair<HttpMethod, JsonElement>>()
        MockEngine { request ->
            val payload = json.parseToJsonElement(request.body.toByteArray().decodeToString())
            writes += request.method to payload.jsonObject.getValue("data")
            respond("", HttpStatusCode.NoContent)
        }.use { engine ->
            JsonApiClient(BASE) {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
            }.use { client ->
                val path = "posts/1/relationships/"
                val person = ResourceIdentifier("people", "1")
                assertEquals("1", person.requiredId)
                assertNull(client.replaceToOne(path + "author", person))
                client.replaceToOne(path + "author", null)
                client.updateToMany(path + "editors", HttpMethod.Post, listOf(person))
                client.updateToMany(path + "editors", HttpMethod.Delete, listOf(person))
                client.updateToMany(path + "editors", HttpMethod.Patch, emptyList())
                assertFailsWith<IllegalArgumentException> {
                    client.updateToMany(path + "editors", HttpMethod.Put, emptyList())
                }
                client.write(HttpMethod.Post, "people", Resource("people", lid = "draft"))
            }
        }
        val one = json.parseToJsonElement("""{"type":"people","id":"1"}""")
        val many = JsonArray(listOf(one))
        assertEquals(
            listOf(
                HttpMethod.Patch to one,
                HttpMethod.Patch to JsonNull,
                HttpMethod.Post to many,
                HttpMethod.Delete to many,
                HttpMethod.Patch to JsonArray(emptyList()),
                HttpMethod.Post to json.parseToJsonElement("""{"type":"people","lid":"draft"}"""),
            ),
            writes,
        )
    }

    @Test
    fun negotiationQuotesUriListsAndChecksResponseExtensions() = runTest {
        Negotiation().checkResponse(ContentType.Application.Json)
        val options = Negotiation(setOf("urn:one", "urn:two"), setOf("https://example.org/p"))
        val expected = """application/vnd.api+json; ext="urn:one urn:two"; profile="https://example.org/p""""
        MockEngine { request ->
            assertEquals(expected, request.headers[HttpHeaders.Accept])
            assertEquals(expected, request.body.contentType.toString())
            val ext = if (request.url.encodedPath.endsWith("/ok")) "urn:two" else "urn:unknown"
            respond(
                """{"data":null}""",
                headers = headersOf(
                    HttpHeaders.ContentType,
                    """application/vnd.api+json; ext="$ext"; profile="urn:unknown"; other=ignored""",
                ),
            )
        }.use { engine ->
            JsonApiClient(BASE) {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
                negotiation =
                    options
            }.use { client ->
                assertNotNull(client.write(HttpMethod.Post, "ok", Resource("posts")))
                assertFailsWith<IllegalArgumentException> { client.write(HttpMethod.Post, "bad", Resource("posts")) }
            }
        }
        assertFailsWith<IllegalArgumentException> { Negotiation(setOf("urn:one urn:two")) }
        assertFailsWith<IllegalArgumentException> { Negotiation(profiles = setOf("relative")) }
    }

    @Test
    fun strictValidationTraversesChainsAndRejectsDisconnectedCycles() = runTest {
        val disconnected = fixture("jsonapi/disconnected")
        Validation.SparseFieldsets.validate(disconnected)
        Validation.Strict.validate(fixture("validation"))
        MockEngine { request ->
            respond(
                when (request.url.encodedPath.substringAfterLast('/')) {
                    "article" -> fixture("jsonapi/compound")
                    "errors" -> fixture("validation")
                    else -> disconnected
                },
                headers = headersOf(HttpHeaders.ContentType, "application/vnd.api+json"),
            )
        }.use { engine ->
            JsonApiClient(BASE) {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
                validation =
                    Validation.Strict
            }.use { client ->
                assertEquals("1", client.get("article").single().id)
                assertFailsWith<IllegalArgumentException> { client.get("disconnected") }
                assertFailsWith<IllegalArgumentException> { client.get("errors") }
            }
            JsonApiClient(BASE) {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
            }.use { client ->
                assertEquals("1", client.get("disconnected").single().id)
            }
        }
    }
}
