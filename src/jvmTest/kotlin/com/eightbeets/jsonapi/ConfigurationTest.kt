package com.eightbeets.jsonapi

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

private const val ITEM = """{"data":{"type":"items","id":"1"}}"""

class ConfigurationTest {
    @Test
    fun publicApisNeedNoCredentialOrLanguage() = runTest {
        var requests = 0
        MockEngine {
            requests++
            assertNull(it.headers[HttpHeaders.Authorization])
            assertNull(it.headers[HttpHeaders.AcceptLanguage])
            if (it.method == HttpMethod.Get) {
                respond("{}", HttpStatusCode.Unauthorized)
            } else {
                respond("", HttpStatusCode.NoContent)
            }
        }.use { engine ->
            JsonApiClient("https://example.org") { this.engine = engine }.use { client ->
                assertEquals(401, assertFailsWith<ApiException> { client.get("items/1") }.status)
                assertEquals(ApiResult.NoContent, client.writeResult(HttpMethod.Delete, "items/1"))
            }
        }
        assertEquals(2, requests)
    }

    @Test
    fun anonymousResponsesAreRevalidated() = runTest {
        val sent = mutableListOf<String?>()
        MockEngine {
            sent += it.headers[HttpHeaders.IfNoneMatch]
            val status = if (sent.last() == null) HttpStatusCode.OK else HttpStatusCode.NotModified
            respond(if (sent.last() == null) ITEM else "", status, headersOf(HttpHeaders.ETag, "\"a\""))
        }.use { engine ->
            JsonApiClient("https://example.org") {
                this.engine = engine
                cache { entries = 1 }
            }.use { client ->
                repeat(2) { assertEquals("1", client.get("items/1").single().id) }
            }
        }
        assertEquals(listOf(null, "\"a\""), sent)
    }

    @Test
    fun headerCredentialsAreSentUnchangedAndRefreshedOnce() = runTest {
        var key = "old"
        val sent = mutableListOf<String?>()
        MockEngine {
            assertNull(it.headers[HttpHeaders.Authorization])
            sent += it.headers["X-Api-Key"]
            if (sent.last() == "old") respond("{}", HttpStatusCode.Unauthorized) else respond(ITEM)
        }.use { engine ->
            JsonApiClient("https://example.org") {
                auth = HeaderAuth("X-Api-Key", { key }) { key = "new" }
                this.engine =
                    engine
            }
                .use { assertEquals("1", it.get("items/1").single().id) }
            JsonApiClient("https://example.org") {
                auth = HeaderAuth("X-Api-Key", "fixed")
                this.engine = engine
            }
                .use { it.get("items/1") }
        }
        assertEquals(listOf<String?>("old", "new", "fixed"), sent)
        assertFailsWith<IllegalArgumentException> { HeaderAuth("Bad Header", "key") }
    }

    @Test
    fun cleartextIsOptInAndNeverAllowsADowngrade() = runTest {
        assertFailsWith<IllegalArgumentException> { JsonApiClient("http://localhost:8080") }
        assertFailsWith<IllegalArgumentException> { JsonApiClient("ftp://localhost") { allowCleartext = true } }
        MockEngine { respond(ITEM) }.use { engine ->
            JsonApiClient("http://localhost:8080") {
                this.engine = engine
                allowCleartext = true
            }.use { client ->
                assertEquals("1", client.get("items/1").single().id)
            }
            JsonApiClient("https://example.org") {
                this.engine = engine
                allowCleartext = true
            }.use { client ->
                assertFailsWith<IllegalArgumentException> { client.page("http://example.org/items") }
            }
        }
    }
}
