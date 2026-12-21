package com.eightbeets.jsonapi

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.Duration.Companion.milliseconds

/** Public value types compare by every property and survive a JSON round trip, defaults included. */
class ValueSemanticsTest {
    private val meta = buildJsonObject { put("k", 1) }
    private val otherMeta = buildJsonObject { put("k", 2) }
    private val links = mapOf("self" to Link("https://example.org/a"))

    /** [build] makes equal instances; each of [variants] differs from it in exactly one property. */
    private fun <T : Any> assertValue(build: () -> T, empty: T, vararg variants: T) {
        val value = build()
        val same = build()
        assertEquals(value, value)
        assertEquals(value, same)
        assertEquals(value.hashCode(), same.hashCode())
        assertEquals(value.toString(), same.toString())
        assertNotEquals<Any?>(value, null)
        assertNotEquals<Any>(value, "other")
        assertNotEquals(value, empty)
        assertEquals(empty.hashCode(), empty.hashCode())
        variants.forEach { assertNotEquals(value, it, "$it") }
    }

    private fun <T> assertRoundTrip(serializer: KSerializer<T>, vararg values: T) = values.forEach {
        assertEquals(it, json.decodeFromString(serializer, json.encodeToString(serializer, it)))
    }

    private fun resource(
        id: String? = "1",
        attributes: Map<String, Int> = mapOf("a" to 1),
        relationships: Map<String, Relationship> = mapOf("r" to Relationship(meta = this.meta)),
        links: Links = this.links,
        meta: JsonObject? = this.meta,
        lid: String? = "l",
        type: String = "items",
    ) = Resource(
        type,
        id,
        buildJsonObject { attributes.forEach { (k, v) -> put(k, v) } },
        relationships,
        links,
        meta,
        lid,
    )

    @Test
    fun resourcesCompareEveryMember() {
        assertValue(
            { resource() },
            Resource("items"),
            resource(type = "other"),
            resource(id = "2"),
            resource(attributes = mapOf("a" to 2)),
            resource(relationships = emptyMap()),
            resource(links = emptyMap()),
            resource(meta = otherMeta),
            resource(lid = "m"),
        )
        assertRoundTrip(Resource.serializer(), resource(), Resource("items", "1"))
    }

    private fun link(
        href: String = "https://example.org/a",
        rel: String? = "next",
        describedby: String? = "https://example.org/schema",
        title: String? = "Next",
        type: String? = "text/html",
        hreflang: List<String> = listOf("en"),
        meta: JsonObject? = this.meta,
    ) = Link(href, rel, describedby?.let(::JsonPrimitive), title, type, hreflang, meta)

    @Test
    fun linksCompareEveryMember() {
        assertValue(
            { link() },
            Link("https://example.org/a"),
            link(href = "https://example.org/b"),
            link(rel = "prev"),
            link(describedby = "https://example.org/other"),
            link(title = "Previous"),
            link(type = "application/json"),
            link(hreflang = listOf("ca")),
            link(meta = otherMeta),
        )
        assertRoundTrip(Link.serializer(), link(), Link("https://example.org/a"))
    }

    private fun error(
        code: String? = "taken",
        title: String? = "Taken",
        status: String? = "409",
        source: ErrorSource? = ErrorSource("/data", "filter", "If-Match"),
        id: String? = "e1",
        detail: String? = "Already taken",
        links: Links = this.links,
        meta: JsonObject? = this.meta,
    ) = ApiError(code, title, status, source, id, detail, links, meta)

    @Test
    fun errorsCompareEveryMember() {
        assertValue(
            { error() },
            ApiError(),
            error(code = "other"),
            error(title = "Other"),
            error(status = "422"),
            error(source = ErrorSource()),
            error(id = "e2"),
            error(detail = "Other"),
            error(links = emptyMap()),
            error(meta = otherMeta),
        )
        assertValue(
            { ErrorSource("/data", "filter", "If-Match") },
            ErrorSource(),
            ErrorSource("/meta", "filter", "If-Match"),
            ErrorSource("/data", "sort", "If-Match"),
            ErrorSource("/data", "filter", "Accept"),
        )
        val info = JsonApiInfo("1.1")
        assertValue(
            { ErrorDocument(listOf(error()), meta, links, info) },
            ErrorDocument(),
            ErrorDocument(emptyList(), meta, links, info),
            ErrorDocument(listOf(error()), otherMeta, links, info),
            ErrorDocument(listOf(error()), meta, emptyMap(), info),
            ErrorDocument(listOf(error()), meta, links, null),
        )
        assertRoundTrip(ApiError.serializer(), error(), ApiError())
        assertRoundTrip(ErrorSource.serializer(), ErrorSource("/data", "filter", "If-Match"), ErrorSource())
        assertRoundTrip(ErrorDocument.serializer(), ErrorDocument(listOf(error()), meta, links, info), ErrorDocument())
    }

    @Test
    fun implementationInfoComparesEveryMember() {
        val ext = listOf("https://example.org/ext")
        val profile = listOf("https://example.org/profile")
        assertValue(
            { JsonApiInfo("1.1", ext, profile, meta) },
            JsonApiInfo(),
            JsonApiInfo("1.0", ext, profile, meta),
            JsonApiInfo("1.1", emptyList(), profile, meta),
            JsonApiInfo("1.1", ext, emptyList(), meta),
            JsonApiInfo("1.1", ext, profile, otherMeta),
        )
        assertRoundTrip(JsonApiInfo.serializer(), JsonApiInfo("1.1", ext, profile, meta), JsonApiInfo())
    }

    @Test
    fun cursorMetadataComparesEveryMember() {
        val estimate = EstimatedTotal(100)
        assertValue({ estimate }, EstimatedTotal(), EstimatedTotal(200))
        assertValue(
            { CursorMetadata(10, estimate, true, "c", 50) },
            CursorMetadata(),
            CursorMetadata(11, estimate, true, "c", 50),
            CursorMetadata(10, EstimatedTotal(), true, "c", 50),
            CursorMetadata(10, estimate, false, "c", 50),
            CursorMetadata(10, estimate, true, "d", 50),
            CursorMetadata(10, estimate, true, "c", 60),
        )
        assertRoundTrip(CursorMetadata.serializer(), CursorMetadata(10, estimate, true, "c", 50), CursorMetadata())
        assertRoundTrip(EstimatedTotal.serializer(), estimate, EstimatedTotal())
    }

    @Test
    fun identifiersCompareEveryMember() {
        assertValue(
            { ResourceIdentifier("items", "1", "l", meta) },
            ResourceIdentifier("items", "1"),
            ResourceIdentifier("other", "1", "l", meta),
            ResourceIdentifier("items", "2", "l", meta),
            ResourceIdentifier("items", "1", "m", meta),
            ResourceIdentifier("items", "1", "l", otherMeta),
        )
        assertRoundTrip(
            ResourceIdentifier.serializer(),
            ResourceIdentifier("items", "1", "l", meta),
            ResourceIdentifier("items", lid = "l"),
        )
    }

    @Test
    fun requestEventsCompareEveryMember() {
        val error = IllegalStateException("offline")
        assertValue(
            { RequestEvent("GET", "https://example.org", 200, 5.milliseconds, error) },
            RequestEvent("GET", "https://example.org", null, 5.milliseconds, null),
            RequestEvent("POST", "https://example.org", 200, 5.milliseconds, error),
            RequestEvent("GET", "https://example.org/b", 200, 5.milliseconds, error),
            RequestEvent("GET", "https://example.org", 500, 5.milliseconds, error),
            RequestEvent("GET", "https://example.org", 200, 6.milliseconds, error),
            RequestEvent("GET", "https://example.org", 200, 5.milliseconds, null),
        )
    }

    @Test
    fun documentsSurviveARoundTrip() {
        val full = Document(
            JsonArray(listOf(json.encodeToJsonElement(Resource.serializer(), resource()))),
            meta,
            links,
            listOf(resource(id = "2")),
            JsonApiInfo("1.1"),
        )
        listOf(full, Document()).forEach {
            val copy = json.decodeFromString(Document.serializer(), json.encodeToString(Document.serializer(), it))
            assertEquals(it.data, copy.data)
            assertEquals(it.meta, copy.meta)
            assertEquals(it.links, copy.links)
            assertEquals(it.included, copy.included)
            assertEquals(it.jsonapi, copy.jsonapi)
        }
    }
}
