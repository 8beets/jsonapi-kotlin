package com.eightbeets.jsonapi

import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlin.test.*

class ConditionalTest {
    @Serializable
    private data class Post(val title: String)

    private val root = "https://example.org/api"
    private val body = """{"data":{"type":"posts","id":"1","attributes":{"title":"First"}}}"""
    private val tag = "\"v1\""
    private val tagged = headersOf(HttpHeaders.ETag, tag)

    @Test
    fun cacheSeparatesQueriesEvictsAndInvalidatesAfterWrites() = runTest {
        val validators = mutableListOf<String?>()
        MockEngine { request ->
            if (request.method == HttpMethod.Delete) return@MockEngine respond("", HttpStatusCode.NoContent)
            val sent = request.headers[HttpHeaders.IfNoneMatch]
            validators += sent
            if (sent == tag) respond("", HttpStatusCode.NotModified) else respond(body, headers = tagged)
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth("a")
                language = "en"
                this.engine = engine
                cache { entries = 1 }
            }.use { client ->
                val first = client.get("posts")
                assertSame(first, client.get("posts"))
                client.get("posts", mapOf("filter[q]" to "other"))
                client.get("posts")
                client.write(HttpMethod.Delete, "posts/1")
                client.get("posts")
            }
        }
        assertEquals(listOf(null, tag, null, null, null), validators)
    }

    @Test
    fun rotationAndNoStorePreventReuse() = runTest {
        var token = "a"
        MockEngine { request ->
            assertNull(request.headers[HttpHeaders.IfNoneMatch])
            respond(
                body,
                headers = headers {
                    append(HttpHeaders.ETag, tag)
                    if (token == "b") append(HttpHeaders.CacheControl, "private, no-store")
                },
            )
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth({ token })
                language = "en"
                this.engine = engine
                cache {
                    entries =
                        2
                }
            }.use { client ->
                client.get("posts")
                token = "b"
                repeat(2) { client.get("posts") }
            }
        }
    }

    @Test
    fun simultaneousUnauthorizedReadsRefreshOnce() = runTest {
        val both = CompletableDeferred<Unit>()
        val mutex = Mutex()
        var attempts = 0
        var token = "old"
        var refreshes = 0
        val auth = BearerAuth({ token }) {
            refreshes++
            token = "new"
        }
        MockEngine { request ->
            if (request.headers[HttpHeaders.Authorization] == "Bearer old") {
                mutex.withLock { if (++attempts == 2) both.complete(Unit) }
                both.await()
                respond("", HttpStatusCode.Unauthorized)
            } else {
                assertEquals("Bearer new", request.headers[HttpHeaders.Authorization])
                respond(body)
            }
        }.use { engine ->
            JsonApiClient(root) {
                this.auth = auth
                language = "en"
                this.engine = engine
            }.use { client ->
                val rows = List(2) { async { client.get("posts/1").single().id } }.awaitAll()
                assertEquals(listOf("1", "1"), rows)
            }
        }
        assertEquals(1, refreshes)
    }

    @Test
    fun unauthorizedWritesAreNeverReplayed() = runTest {
        var calls = 0
        MockEngine {
            calls++
            respond("", HttpStatusCode.Unauthorized)
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth({ "old" }) { fail() }
                language = "en"
                this.engine = engine
            }.use { client ->
                val result = client.writeResult(HttpMethod.Post, "posts", Resource("posts"))
                assertEquals(401, assertIs<ApiResult.Failure>(result).error.status)
            }
        }
        assertEquals(1, calls)
    }

    @Test
    fun explicitReadsAndConditionalWritesUseTheSameValidator() = runTest {
        var writes = 0
        MockEngine { request ->
            if (request.method == HttpMethod.Get) {
                val sent = request.headers[HttpHeaders.IfNoneMatch]
                if (sent == null) {
                    respond(body, headers = tagged)
                } else {
                    assertEquals(tag, sent)
                    respond("", HttpStatusCode.NotModified, tagged)
                }
            } else {
                writes++
                assertEquals(tag, request.headers[HttpHeaders.IfMatch])
                respond("""{"errors":[{"code":"conflict"}]}""", HttpStatusCode.PreconditionFailed)
            }
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
            }.use { client ->
                val posts = client.endpoint<Post>("posts")
                val first = assertIs<Conditional.Modified<DecodedResource<Post>>>(posts.findIfChanged("1"))
                assertEquals("First", first.value.attributes.title)
                assertEquals(tag, first.etag)
                assertEquals(Conditional.NotModified(tag), posts.findIfChanged("1", first.etag))
                val result = posts.patch("1", tag) { field(Post::title) set "Changed" }
                assertEquals(412, assertIs<ApiResult.Failure>(result).error.status)
                assertIs<ApiResult.Failure>(posts.delete("1", tag))
                assertFailsWith<IllegalArgumentException> { posts.delete("1", "W/$tag") }
                assertFailsWith<IllegalArgumentException> { client.getIfChanged("posts", "invalid") }
            }
        }
        assertEquals(2, writes)
    }

    @Test
    fun providerReturningTheSameTokenDoesNotLoop() = runTest {
        var calls = 0
        var refreshes = 0
        MockEngine {
            calls++
            respond("", HttpStatusCode.Unauthorized)
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth({ "expired" }) { refreshes++ }
                language = "en"
                this.engine =
                    engine
            }.use {
                assertIs<ApiResult.Failure>(it.getResult("posts"))
            }
        }
        assertEquals(1, calls)
        assertEquals(1, refreshes)
    }

    @Test
    fun rejectsUnsolicitedOrMismatchedNotModified() = runTest {
        MockEngine { respond("", HttpStatusCode.NotModified, tagged) }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
            }.use { client ->
                assertFailsWith<IllegalArgumentException> { client.get("posts") }
                assertFailsWith<IllegalArgumentException> { client.getIfChanged("posts", "\"other\"") }
                assertEquals(Conditional.NotModified(tag), client.getIfChanged("posts", "W/$tag"))
            }
        }
    }

    @Test
    fun relationshipPreconditionsAreForwarded() = runTest {
        MockEngine { request ->
            assertEquals(tag, request.headers[HttpHeaders.IfMatch])
            respond("", HttpStatusCode.NoContent)
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
            }.use { client ->
                client.replaceToOne("posts/1/relationships/author", null, tag)
                client.updateToMany("posts/1/relationships/tags", HttpMethod.Patch, emptyList(), tag)
            }
        }
    }

    @Test
    fun lateReadCannotRestoreAnInvalidatedEntry() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var calls = 0
        MockEngine { request ->
            if (request.method == HttpMethod.Put) return@MockEngine respond("", HttpStatusCode.NoContent)
            if (++calls == 1) {
                started.complete(Unit)
                finish.await()
            }
            assertNull(request.headers[HttpHeaders.IfNoneMatch])
            respond(body, headers = tagged)
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
                cache { entries = 2 }
            }.use { client ->
                val late = async { client.get("posts") }
                started.await()
                client.write(HttpMethod.Put, "posts/1")
                finish.complete(Unit)
                late.await()
                client.get("posts")
            }
        }
        assertEquals(2, calls)
    }

    @Test
    fun concurrentReadersShareOneRequestAndCanCancelIndependently() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var calls = 0
        MockEngine {
            calls++
            started.complete(Unit)
            finish.await()
            respond(body, headers = tagged)
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
                cache { entries = 2 }
            }.use { client ->
                val first = async { client.get("posts") }
                started.await()
                val second = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { client.get("posts") }
                first.cancel()
                first.join()
                finish.complete(Unit)
                assertEquals("1", second.await().single().id)
                assertEquals(1, calls)
                client.get("posts")
                assertEquals(2, calls)
            }
        }
    }

    @Test
    fun byteLimitCountsUtf8EvictsOldestAndSkipsOversizedDocuments() = runTest {
        val seen = mutableListOf<String?>()
        MockEngine { request ->
            seen += request.headers[HttpHeaders.IfNoneMatch]
            val text = if (request.url.encodedPath.endsWith(
                    "/big",
                )
            ) {
                body.replace("First", "é".repeat(body.length))
            } else {
                body
            }
            respond(text, headers = tagged)
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
                cache {
                    entries = 5
                    bytes =
                        body.length * 2
                }
            }.use { client ->
                for (id in listOf("1", "2", "1", "3", "big", "big", "1", "2")) client.get("posts/$id")
            }
        }
        assertEquals(listOf(null, null, tag, null, null, null, tag, null), seen)
    }

    @Test
    fun stateWritesKeepOtherArticlesAndRevalidateRelatedCollections() = runTest {
        val seen = mutableListOf<String?>()
        MockEngine { request ->
            if (request.method == HttpMethod.Put) return@MockEngine respond("", HttpStatusCode.NoContent)
            seen += request.headers[HttpHeaders.IfNoneMatch]
            respond(body, headers = tagged)
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
                cache { entries = 4 }
            }.use { client ->
                val paths = listOf("articles/1", "articles/10", "items", "sidebar")
                for (path in paths) client.get(path)
                client.write(HttpMethod.Put, "articles/1/read")
                for (path in paths) client.get(path)
            }
        }
        assertEquals(listOf(null, null, null, null, null, tag, tag, tag), seen)
    }

    @Test
    fun credentialRotationSeparatesOverlappingRequestsAndLateResults() = runTest {
        var token = "old"
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val newTag = "\"new\""
        val validators = mutableListOf<String?>()
        MockEngine { request ->
            if (request.headers[HttpHeaders.Authorization] == "Bearer old") {
                started.complete(Unit)
                finish.await()
                respond(body, headers = tagged)
            } else {
                validators += request.headers[HttpHeaders.IfNoneMatch]
                respond(body.replace("First", "Second"), headers = headersOf(HttpHeaders.ETag, newTag))
            }
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth({ token })
                language = "en"
                this.engine = engine
                cache {
                    entries =
                        2
                }
            }.use { client ->
                val old = async { client.get("posts") }
                started.await()
                token = "new"
                val fresh = client.get("posts")
                finish.complete(Unit)
                assertNotEquals(old.await().single().attributes, fresh.single().attributes)
                client.get("posts")
            }
        }
        assertEquals(listOf(null, newTag), validators)
    }

    @Test
    fun failedRequestCanBeRetried() = runTest {
        var calls = 0
        MockEngine {
            if (++calls == 1) {
                respond("", HttpStatusCode.NotModified)
            } else {
                respond(body, headers = tagged)
            }
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
                cache { entries = 1 }
            }.use { client ->
                assertFailsWith<IllegalArgumentException> { client.get("posts") }
                assertEquals("1", client.get("posts").single().id)
            }
        }
    }

    @Test
    fun invalidLimitsAreRejectedBeforeCreatingTheEngine() {
        assertFailsWith<IllegalArgumentException> {
            JsonApiClient(root) {
                auth = BearerAuth("token")
                language = "en"
                cache {
                    entries = 1
                    bytes = 0
                }
            }
        }
        assertFailsWith<IllegalArgumentException> {
            JsonApiClient(root) {
                auth = BearerAuth("token")
                language = "en"
                cache { entries = -1 }
            }
        }
    }

    @Test
    fun explicitReadsBypassTheAutomaticCacheAndUnsupportedVaryIsNotStored() = runTest {
        var calls = 0
        MockEngine { request ->
            assertNull(request.headers[HttpHeaders.IfNoneMatch])
            calls++
            respond(
                body,
                headers = headers {
                    append(HttpHeaders.ETag, tag)
                    if (calls > 1) append(HttpHeaders.Vary, "X-Custom")
                },
            )
        }.use { engine ->
            JsonApiClient(root) {
                auth = BearerAuth("token")
                language = "en"
                this.engine = engine
                cache { entries = 1 }
            }.use { client ->
                val fresh = assertIs<Conditional.Modified<Document>>(client.getIfChanged("posts"))
                assertEquals(tag, fresh.etag)
                repeat(2) { client.get("posts") }
            }
        }
        assertEquals(3, calls)
    }
}
