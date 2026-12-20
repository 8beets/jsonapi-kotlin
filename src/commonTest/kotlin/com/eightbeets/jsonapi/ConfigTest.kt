package com.eightbeets.jsonapi

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val ROOT = "https://api.example/v1"
private val jsonApi = headersOf(HttpHeaders.ContentType, "application/vnd.api+json")

class ConfigTest {
    private fun withClient(
        handler: MockRequestHandler,
        configure: JsonApiConfig.() -> Unit = {},
        test: suspend JsonApiClient.() -> Unit,
    ) = runTest {
        MockEngine(handler).use { mock ->
            JsonApiClient(ROOT) {
                engine = mock
                configure()
            }.use { it.test() }
        }
    }

    @Test
    fun userAgentIsSentOnlyWhenConfigured(): TestResult {
        val agents = mutableListOf<String?>()
        val handler: MockRequestHandler = {
            agents += it.headers[HttpHeaders.UserAgent]
            respond("""{"data":null}""", headers = jsonApi)
        }
        return withClient(handler, { userAgent = "reader/1.0" }) {
            get("me")
            assertEquals(listOf<String?>("reader/1.0"), agents)
        }
    }

    @Test
    fun loggerSeesEveryAttemptWithoutHeaders(): TestResult {
        var attempts = 0
        val events = mutableListOf<RequestEvent>()
        return withClient(
            {
                attempts++
                if (attempts < 3) {
                    respondError(HttpStatusCode.BadGateway)
                } else {
                    respond("""{"data":null}""", headers = jsonApi)
                }
            },
            { logger = RequestLogger { events += it } },
        ) {
            get("items", mapOf("page[size]" to "2"))
            assertEquals(listOf<Int?>(502, 502, 200), events.map { it.status })
            assertTrue(events.all { it.method == "GET" && it.url == "$ROOT/items?page%5Bsize%5D=2" })
            assertTrue(events.all { it.error == null })
            assertFalse(events.toString().contains("Bearer"))
        }
    }

    @Test
    fun retriesCanBeTurnedOff(): TestResult {
        assertFailsWith<IllegalArgumentException> { JsonApiConfig().retries = -1 }
        var attempts = 0
        return withClient({
            attempts++
            respondError(HttpStatusCode.ServiceUnavailable)
        }, { retries = 0 }) {
            assertEquals(503, assertFailsWith<ApiException> { get("items") }.status)
            assertEquals(1, attempts)
        }
    }

    @Test
    fun requestTimeoutApplies() = withClient({
        delay(5.seconds)
        respond("""{"data":null}""", headers = jsonApi)
    }, {
        retries = 0
        timeouts { request = 100.milliseconds }
    }) {
        assertFailsWith<HttpRequestTimeoutException> { get("slow") }
    }

    @Test
    fun cacheSettingsAreChecked() {
        val config = JsonApiConfig()
        config.cache { entries = 10 }
        assertEquals(10, config.cache.entries)
        assertEquals(1_048_576, config.cache.bytes)
        assertNull(config.timeouts.request)
        assertFailsWith<IllegalArgumentException> { config.cache { bytes = 0 } }
    }

    @Test
    fun serverFaultsAreProtocolErrorsAndCallerMistakesAreNot() = withClient({
        if (it.method == HttpMethod.Patch) {
            respond("""{"data":{"type":"articles","id":"2"}}""", headers = jsonApi)
        } else {
            respond("not json", headers = jsonApi)
        }
    }, { validation = Validation.Strict }) {
        assertIs<JsonApiProtocolException>(assertFailsWith<IllegalArgumentException> { get("items") })
        val wrongIdentity = assertFailsWith<JsonApiProtocolException> {
            writeResult(HttpMethod.Patch, "articles/1", Resource("articles", "1", meta = null))
        }
        assertEquals("PATCH response identity mismatch", wrongIdentity.message)
        val callerMistake = assertFailsWith<IllegalArgumentException> { get("../admin") }
        assertFalse(callerMistake is JsonApiProtocolException)
    }
}
