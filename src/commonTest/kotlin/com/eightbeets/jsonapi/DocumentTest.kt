package com.eightbeets.jsonapi

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DocumentTest {
    @Test
    fun matchesExactCodesAcrossAllErrors() {
        val errors = listOf(ApiError(title = "Invalid request"), ApiError(code = "INVALID_CURSOR"))
        val failure = ApiException(400, errors, null)
        assertTrue(failure.hasCode("INVALID_CURSOR"))
        assertFalse(failure.hasCode("invalid_cursor"))
        assertFalse(failure.hasCode("INVALID"))
        assertFalse(ApiException(502, emptyList(), null).hasCode("INVALID_CURSOR"))
    }

    @Test
    fun findsErrorsByPointerAndParameter() {
        val title = ApiError(title = "Too short", source = ErrorSource(pointer = "/data/attributes/title"))
        val titleAgain = ApiError(title = "Not capitalised", source = ErrorSource(pointer = "/data/attributes/title"))
        val size = ApiError(source = ErrorSource(parameter = "page[size]"))
        val failure = ApiException(422, listOf(title, ApiError(code = "OTHER"), size, titleAgain), null)
        assertEquals(listOf(title, titleAgain), failure.errorsAt("/data/attributes/title"))
        assertEquals(emptyList(), failure.errorsAt("/data/attributes"))
        assertEquals(listOf(size), failure.errorsForParameter("page[size]"))
        assertEquals(emptyList(), failure.errorsForParameter("page[Size]"))
    }

    @Test
    fun missingLinksOnlyAndNullRelationshipsHaveNoReferences() {
        val item = Resource(
            "items",
            relationships = mapOf(
                "linksOnly" to Relationship(links = mapOf("self" to Link("self"))),
                "author" to Relationship(JsonNull),
            ),
        )
        assertEquals(setOf("linksOnly", "author"), item.relationships.keys)
        for (name in listOf("missing", "linksOnly", "author")) {
            assertTrue(item.references(name).isEmpty(), name)
        }
        val empty = Document()
        assertEquals(JsonNull, empty.data)
        assertTrue(empty.resources.isEmpty())
    }

    @Test
    fun compoundDocumentPreservesLinkOrderAndUnresolvedSlots() {
        val linkage = json.decodeFromString<Relationship>(
            """{"data":[{"type":"people","id":"02"},{"type":"people","id":"missing"},{"type":"people","id":"01"}]}""",
        )
        val first = Resource("people", "01")
        val second = Resource("people", "02")
        val item = Resource("items", "entry", relationships = mapOf("authors" to linkage))
        val document = Document(data = json.encodeToJsonElement(item), included = listOf(first, second))
        assertEquals(item, document.single())
        assertEquals(first, document[ResourceIdentifier("people", "01")])
        assertEquals(null, document[ResourceIdentifier("items", "01")])
        assertFailsWith<IllegalArgumentException> { item.reference("authors") }
        assertEquals(listOf("02", "missing", "01"), item.references("authors").map { it.id })
        assertEquals(listOf(second, null, first), document.related(item, "authors"))
    }

    @Test
    fun includedResourcesNeedAnIdentity() {
        val item = Resource(
            "items",
            relationships = mapOf(
                "author" to json.decodeFromString<Relationship>("""{"data":{"type":"people","id":"01"}}"""),
            ),
        )
        assertEquals(ResourceIdentifier("people", "01"), item.reference("author"))
        val malformed = """{"included":[{"type":"people"}]}"""
        val documents = listOf(
            Document(included = listOf(Resource("people"))),
            json.decodeFromString<Document>(malformed),
        )
        for (document in documents) {
            assertFailsWith<IllegalArgumentException> { document.related(item, "author") }
        }
    }

    @Test
    fun resourceAndRelationshipLinksRoundTripWithMetadata() {
        val resource = json.decodeFromString<Resource>(
            """{
          "type":"articles","id":"a","meta":{"revision":2},
          "links":{"self":{"href":"/articles/a","rel":"self","type":"text/html",
            "describedby":{"href":"/schema"},"title":"Read","hreflang":["en","fr"],"meta":{"x":1}}},
          "relationships":{
            "author":{"data":null},
            "comments":{"links":{"related":"/comments","next":null},"meta":{"count":0}}
          }}""",
        )
        val link = resource.links.getValue("self")!!
        assertEquals("/articles/a", link.href)
        assertEquals("self", link.rel)
        assertEquals("text/html", link.type)
        assertEquals(json.parseToJsonElement("""{"href":"/schema"}"""), link.describedby)
        assertEquals("Read", link.title)
        assertEquals(listOf("en", "fr"), link.hreflang)
        assertEquals("1", link.meta?.get("x").toString())
        assertEquals("2", resource.meta?.get("revision").toString())
        assertEquals(JsonNull, resource.relationships.getValue("author").data)
        val comments = resource.relationships.getValue("comments")
        assertEquals(null, comments.data)
        assertEquals("/comments", comments.links["related"]?.href)
        assertEquals(null, comments.links.getValue("next"))
        assertEquals("0", comments.meta?.get("count").toString())
        assertEquals(resource, json.decodeFromString<Resource>(json.encodeToString(resource)))
    }

    @Test
    fun invalidLinkValuesAreRejected() {
        for (invalid in listOf("false", "[]", "{}", """{"href":"/","hreflang":true}""")) {
            assertFailsWith<kotlinx.serialization.SerializationException>(invalid) {
                json.decodeFromString<Document>("""{"links":{"self":$invalid}}""")
            }
        }
    }

    @Test
    fun localAndServerIdentifiersAreDistinctAndMetadataIsNotIdentity() {
        val document = json.decodeFromString<Document>(
            """{
          "jsonapi":{"version":"1.1","ext":["urn:ext"],"profile":["urn:profile"],"meta":{"v":1}},
          "data":{"type":"posts","id":"p","relationships":{"authors":{"data":[
            {"type":"people","lid":"x","meta":{"role":"editor"}},
            {"type":"people","id":"x"},{"type":"people","lid":"y"}]}}},
          "included":[{"type":"people","lid":"x"},{"type":"people","id":"x","lid":"y"}]}""",
        )
        val info = requireNotNull(document.jsonapi)
        assertEquals("1.1", info.version)
        assertEquals(listOf("urn:ext"), info.ext)
        assertEquals(listOf("urn:profile"), info.profile)
        assertEquals("1", info.meta?.get("v").toString())
        assertEquals(JsonApiInfo(), json.decodeFromString<JsonApiInfo>("{}"))
        val row = document.single()
        val local = row.references("authors").first()
        assertEquals("x", local.lid)
        assertEquals("""{"role":"editor"}""", local.meta.toString())
        assertFailsWith<IllegalArgumentException> { local.requiredId }
        val authors = document.related(row, "authors")
        assertEquals("x", authors.first()?.lid)
        assertFailsWith<IllegalArgumentException> { requireNotNull(authors.first()).requiredId }
        assertEquals("x", authors[1]?.id)
        assertEquals(authors[1], authors[2])
        assertEquals(authors[1], document[ResourceIdentifier("people", "x", "y")])
        assertEquals(null, document[ResourceIdentifier("posts", lid = "x")])
        assertFailsWith<IllegalArgumentException> { ResourceIdentifier("people") }
    }
}
