# Kotlin JSON:API client

[![Release](https://github.com/8beets/jsonapi-kotlin/actions/workflows/release.yml/badge.svg)](https://github.com/8beets/jsonapi-kotlin/actions/workflows/release.yml)
[![Maven Central](https://img.shields.io/maven-central/v/com.8beets/jsonapi)](https://central.sonatype.com/artifact/com.8beets/jsonapi)
[![API reference](https://img.shields.io/badge/docs-Dokka-blue)](https://8beets.github.io/jsonapi-kotlin/)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE)

A Kotlin Multiplatform client for [JSON:API 1.1](https://jsonapi.org/format/1.1/) servers, built on Ktor and
kotlinx.serialization. It supports the JVM and Android, iOS, macOS, Linux, Windows, JavaScript and WebAssembly.

- Typed resources, relationships, sparse fieldsets and partial updates
- Cursor pagination as Kotlin flows, with an optional AndroidX Paging add-on
- Optional document validation, ETag caching and token refresh
- Credentials are only ever sent to the server you configure

It implements the parts of the specification listed under [Coverage](#coverage) and does not claim full conformance.

## Quick start

Add the library and a [Ktor engine](https://ktor.io/docs/client-engines.html) for each platform:

```kotlin
dependencies {
    implementation("com.8beets:jsonapi:0.4.0")
    implementation("io.ktor:ktor-client-okhttp:3.6.2") // ktor-client-darwin on Apple, ktor-client-curl on Linux
}
```

JavaScript and WebAssembly need no engine. To try unreleased changes, run `./gradlew publishToMavenLocal` in a checkout
and use `0.2.0-SNAPSHOT` with `mavenLocal()`, or point your build at the checkout with `includeBuild`.

The Maven group is `com.8beets`. Kotlin package names cannot start with a digit, so imports use `com.eightbeets.jsonapi`.

```kotlin
import com.eightbeets.jsonapi.*
import kotlinx.serialization.Serializable

@Serializable
data class Article(val title: String, val views: Int = 0)

suspend fun main() {
    JsonApiClient("https://example.org/api").use { client ->
        val articles = client.endpoint<Article>("articles")
        println(articles.find("1").attributes.title)
        articles.list { sort(Article::views, Direction.Descending) }
            .collect { println(it.attributes.title) }
    }
}
```

## Configuring the client

Only the base URL is required. Everything else is set in a block, so new settings never break existing code.

```kotlin
JsonApiClient(baseUrl)                                            // public API
JsonApiClient(baseUrl) { auth = BearerAuth(token) }               // Authorization: Bearer …
JsonApiClient(baseUrl) { auth = HeaderAuth("X-Api-Key", key) }    // any other header
JsonApiClient(baseUrl) { language = "ca" }                        // Accept-Language
JsonApiClient("http://localhost:8080") { allowCleartext = true }

JsonApiClient(baseUrl) {
    engine = OkHttp.create()                  // the caller closes it
    userAgent = "reader/2.1"
    retries = 0                               // GETs only. Default 2
    timeouts { request = 30.seconds; connect = 5.seconds }
    cache { entries = 50 }
    logger = RequestLogger { println("${it.method} ${it.url} ${it.status} in ${it.duration}") }
}
```

The base URL must use HTTPS unless you set `allowCleartext`. Credentials are then sent unencrypted, so use it only
for local development. The client never follows redirects, and rejects links to another scheme, host, port or path root.
The logger sees every attempt, including retries, but never headers or bodies, so credentials stay out of logs.

## Reading and validating documents

By default, the client tolerates unknown members and skips graph validation, so it works with
partial responses. Use the validator explicitly for fixtures, or opt in per client for successful
documents and JSON:API error responses.

```kotlin
Validation.Strict.validate(body) // success or error document

JsonApiClient(baseUrl) { validation = Validation.Strict }.use { client ->
    val page = client.get("items")
    val next = client.page(page.links["next"]?.href)
}
```

A response that breaks the specification throws `JsonApiProtocolException`, including malformed JSON, an
unexpected status or media type, and a write response for a different resource. It extends
`IllegalArgumentException`, so catch it first to tell a faulty server from a mistake in your own call.
With get and write, well-formed HTTP failures throw ApiException with the HTTP status, parsed
errors when available and numeric Retry-After. A proxy returning HTML cannot hide the status.
Use `failure.hasCode("INVALID_CURSOR")` to check every error for an exact, case-sensitive code.
The `failure.code` property still returns only the first error’s code.
For validation errors, `failure.errorsAt("/data/attributes/title")` returns every error for that exact JSON Pointer,
and `failure.errorsForParameter("page[size]")` every error for that query parameter.

## Coverage

| Area | Behavior |
| --- | --- |
| [Top level](https://jsonapi.org/format/1.1/#document-top-level) | Strict checks require data, meta, errors or a negotiated extension member, forbid data with errors and require data for included. The standalone validator accepts error arrays and checks for recognized error members. |
| [Resource objects](https://jsonapi.org/format/1.1/#document-resource-objects) | Typed resources and relationships with JSON attributes and metadata. Validation requires a server id on each primary or included response resource, rejects duplicate identities, reserved id/type field names and attribute/relationship collisions. |
| [Identifiers](https://jsonapi.org/format/1.1/#document-resource-identifier-objects) | IDs are opaque and type-scoped. Server and local IDs occupy separate namespaces. Both can identify the same included resource. Lookup prefers id when both are supplied. Metadata does not affect lookup. |
| [Compound documents](https://jsonapi.org/format/1.1/#document-compound-documents) | Strict checks walk the graph from primary data, including indirect links and cycles. References can point outside the document. Every included resource must be reachable. Use Validation.SparseFieldsets only when a requested fieldset may have removed linkage. It skips reachability for the whole document and retains other checks. |
| [Relationships](https://jsonapi.org/format/1.1/#document-resource-object-relationships) | Checks require data, nonempty links or metadata. Omitted data differs from explicit null. Repeated identifiers in a single linkage array are rejected as a client policy. |
| Links and errors | String, null and object links, optional error fields and typed source members. A single hreflang is normalized to a list. Pagination accepts trusted absolute and relative URLs. Pass the current request path as the second argument to page for query-only or path-relative links. Traversal and network-path links are rejected. |
| [Content negotiation](https://jsonapi.org/format/1.1/#content-negotiation) | Negotiation sets quoted ext and profile lists on Accept and body Content-Type. Successful document responses declaring unadvertised extensions are rejected. Unknown profiles are ignored. Negotiation.Preference adds weighted Accept alternatives in thousandths. Negotiated top-level extension members are available as opaque JSON in document.extensions. |
| [Writes](https://jsonapi.org/format/1.1/#crud-updating-relationships) | write sends a resource. writeOne requires one returned resource. replaceToOne sends PATCH with an identifier or null. updateToMany sends POST to add, PATCH to replace or DELETE to remove identifiers. Supply the relationship endpoint path. Writes are never retried automatically. |

## HTTP results

Use `getResult` and `writeResult` to match on HTTP outcomes. Protocol errors,
network failures and cancellation still throw. The existing methods use
`documentOrThrow()` to return the document or throw the original API exception.

```kotlin
when (val result = client.writeResult(HttpMethod.Post, "articles", article)) {
    is ApiResult.Ok -> println(result.document)
    is ApiResult.Created -> println(result.location)
    is ApiResult.Accepted -> println(result.location) // The body may be absent.
    ApiResult.NoContent -> Unit
    is ApiResult.Failure -> println(result.error.status)
}
```

Location is the original header value and is never followed automatically.
Validated creates compare it with a returned resource self link when both exist.
Validated PATCH responses check resource identity, and relationship writes check
the returned linkage shape on HTTP 200. For negotiated extensions,
`document.extendedDocument` retains the full JSON tree including nested members.
Callers still implement extension semantics.

## Protocol checks

With validation enabled, resource writes check field names, nested attributes, linkage
and aliases before sending. PATCH requires a server ID. Successful GET requires 200,
POST allows 200, 201, 202 or 204, and other writes allow 200, 202 or 204. Successful
documents must use the JSON:API media type. HTTP errors preserve status and expose
top-level metadata, links and version through ApiException.document.

```kotlin
val options = Negotiation(
    profiles = setOf("https://example.org/compact"),
    alternatives = listOf(Negotiation.Preference(Negotiation(), 500)),
)
```

## Boundaries

Checks cover the base document structure and client operations, not a particular
server schema. Callers must still enforce endpoint-specific resource types, path ID
matches, cardinality, permitted attributes, and extension semantics. URI checks are
conservative. Extension fields are not automatically re-emitted on writes. Atomic
Operations and server-side negotiation are outside this client.

## Typed relationships

Use `resource.linkage(name)` to inspect identifiers or pass a resource type to
`document.related` to decode included attributes. The sealed result supports
exhaustive Kotlin matching.

```kotlin
@Serializable
data class Person(val name: String)

val people = resourceType<Person>("people")
val post = document.single()
val label = when (val author = document.related(post, "author", people)) {
    Linkage.Omitted -> "Unknown"
    Linkage.Null -> "No author"
    is Linkage.One -> author.value.included?.attributes?.name ?: "Author not included"
    is Linkage.Many -> error("Expected a to-one author relationship")
}
```

Omitted covers both a missing relationship and a relationship without `data`.
Inspect `post.relationships` if you need to distinguish those cases. An empty
array stays `Many(emptyList())`. Each `Related` keeps the original identifier
and linkage metadata even when the target is absent from `included`. The typed
overload checks every identifier's wire type. For mixed types, use
`post.linkage("contributors").map { ref -> document[ref] }` or the existing
two-argument `document.related` list API.

## Typed queries and pagination

Pair a JSON:API type with the serializer for its attributes. The returned row keeps
the original resource so IDs, metadata and relationship links remain available.

```kotlin
@Serializable
data class Article(val title: String, val views: Int = 0)

val articles = resourceType<Article>("articles")
val titles = client.resources("articles", articles) {
    fields(articles, Article::title, Article::views)
    include("author", "comments.author")
    filter("q", "tea & coffee")
    sort("views", Direction.Descending)
    page("size", "20")
}.take(10).map { it.attributes.title }.toList()
```

Use wire names for fields renamed with `@SerialName`. Pass raw filter values and let
Ktor encode them. Filter and page names depend on the server. Use `client.get(path) { … }`
for one request, `resource.decode(articles)` for a single row, or `client.pages(path)`
to process compound documents. Flows are cold and sequential. Collection starts a
new request, follows trusted next links without replaying the initial parameters,
and stops on cancellation. A repeated cursor fails the collection. Keep the client
open until collection finishes.

### Cursor pagination

```kotlin
val first = client.cursorPage("items") { size(20); include("article") }
val second = first.next()
val back = second?.previous()
val pages = client.cursorPages("items") { size(20) }.take(3).toList()
```

Navigation follows server links on demand and returns null at a missing link.
The flow follows next links only. For a saved boundary, pass the opaque value
from `resource.cursor` to `after(value)` or `before(value)` with the original
filters and sort order. Combine both bounds only on servers supporting ranges.

Page totals and estimates are optional. Inspect `page.metadata` when supplied
and `error.cursorProblem` for profile errors. The server may report the
allowed size in `error.meta?.cursorMetadata?.maxSize`.

### AndroidX Paging

The optional `jsonapi-paging` artifact loads the same pages into an
[AndroidX Paging](https://developer.android.com/topic/libraries/architecture/paging/v3-overview) `Pager`, which adds
loading states, retry and prefetching for lists on screen. It supports the same platforms as the client. AndroidX
libraries come from Google's Maven repository, so add `google()` to your repositories.

```kotlin
implementation("com.8beets:jsonapi-paging:0.4.0")
```

```kotlin
import com.eightbeets.jsonapi.paging.pagingSource

val rows = Pager(PagingConfig(pageSize = 20)) {
    client.pagingSource("articles", articles) { size(20); sort("views", Direction.Descending) }
}.flow
```

Paging follows the server's `next` and `prev` links, so set the page size in the query. The sizes in `PagingConfig`
only control when the next page loads. A refresh starts again from the first request. Failures become Paging load
errors that keep the original exception, and a retry continues from the page that failed.

To build your own items from each page, including related resources, pass a function instead of a type:

```kotlin
client.pagingSource("articles", query { include("author") }) { page ->
    page.resources.map { row -> ArticleRow(row.decode(articles), page.related(row, "author", people)) }
}
```

## Typed endpoints and partial updates

Bind a collection path to an attributes serializer once. The default wire type
is the last path segment. Pass an explicit type for a route such as
`client.endpoint<Article>("me/saved", "articles")`.

```kotlin
@Serializable
data class Post(val title: String, val subtitle: String?, val visible: Boolean)

val posts = client.endpoint<Post>("posts")
val first = posts.find("123")
val recent = posts.list {
    sort(Post::title)
    query { include("author"); size(20) }
}.take(10).toList()

val result = posts.patch("123") {
    field(Post::visible) set false
    field(Post::subtitle).clear()
}
```

The example leaves the title untouched. Each field binds its Kotlin type before
assignment. Only nullable fields support `clear()`. Use
`field(Post::subtitle, "sub-title")` for a renamed field. For custom property
serializers use the lower-level resource API. Typed sorting and fieldsets use
Kotlin names. Use `query { sort("sub-title") }` for a wire name.
Sparse fieldsets must still supply all required constructor properties.

`find` returns one decoded resource. `list` is a cold flow across pages.
`create(value)`, `patch(id)` and `delete(id)` return `ApiResult`. Creation uses
the attributes serializer's normal default-value handling. PATCH sends only
explicit assignments. Supply raw IDs as single path segments. Empty IDs,
dot segments, slashes, backslashes and percent signs are rejected.

## Authentication and conditional requests

Use `BearerAuth(token)` for a fixed token. For rotating tokens, use one provider
and one client per signed-in account. The optional refresh callback must publish a
new token before returning. Use a separate transport for refresh because the
provider serializes token access. `HeaderAuth` works the same way for other headers. Concurrent unauthorized GETs share the refresh.
Each GET can retry authentication once, without the previous validator. Writes
are never replayed. A failed refresh that throws propagates to the caller.

```kotlin
val auth = BearerAuth(
    token = { session.accessToken },
    refresh = { session.refresh() },
)
val client = JsonApiClient(baseUrl) { this.auth = auth; cache { entries = 32 } }
```

With a positive `cache { entries }` limit, overlapping ordinary GETs for the same
credential and full URL share one request per client. Cancelling one caller
leaves the others waiting for the result. The last caller to leave cancels any
unfinished request. The default entry limit of zero disables both features.

Subsequent GETs send `If-None-Match`. A 304 reuses the decoded document.
The cache evicts least recently used responses until both limits are met.
`cache { bytes }` defaults to 1 MiB and counts uncompressed JSON body bytes as a
proxy for memory usage. Decoded objects can occupy more heap. Larger responses
are returned without storage, as are responses with no usable ETag, `no-store`,
or unsupported `Vary` headers.

Token changes clear all entries. Successful writes evict the target path, its
ancestors and descendants across query variants. Other paths retain validators
and still contact the server before reuse. For example, writing `articles/1/read`
evicts `articles/1` while `items` can revalidate changes to read state. Requests
started before a write cannot populate the cache afterward.

If the application owns its representation, use `getIfChanged` or the typed
`findIfChanged` instead. These bypass the automatic cache. Pass the quoted ETag
saved for this account, URL and representation, or null on the first request.

```kotlin
val posts = client.endpoint<Post>("posts")
when (val response = posts.findIfChanged("123", savedTag)) {
    is Conditional.Modified -> save(response.value.attributes, response.etag)
    is Conditional.NotModified -> keepSavedCopy(response.etag)
}
```

For a server that enforces preconditions, pass a strong quoted ETag to
`posts.patch("123", ifMatch = tag) { field(Post::visible) set false }` or
`posts.delete("123", ifMatch = tag)`. The same option is available on
`writeResult`, `replaceToOne` and `updateToMany`. A 412 is an HTTP failure.
Reload and resolve the conflict before resubmitting. Weak tags are valid for
reads only.

## Project

See [Contributing](CONTRIBUTING.md) to build and test the library, the [changelog](CHANGELOG.md) for changes and the
[security policy](SECURITY.md) to report a vulnerability. Licensed under [Apache 2.0](LICENSE).
