package com.eightbeets.jsonapi

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import kotlin.test.*

class LinkageTest {
    @Serializable
    private data class Person(val name: String)

    private val people = resourceType<Person>("people")
    private val document = json.decodeFromString<Document>(
        """{
          "data":{"type":"posts","id":"p","relationships":{
            "linksOnly":{"links":{"related":"/people"}},
            "editor":{"data":null},
            "empty":{"data":[]},
            "author":{"data":{"type":"people","lid":"local"}},
            "reviewers":{"data":[
              {"type":"people","id":"2","meta":{"role":"guest"}},
              {"type":"people","id":"1"}
            ]},
            "absent":{"data":{"type":"people","id":"99"}},
            "mixed":{"data":[{"type":"people","id":"1"},{"type":"posts","id":"p"}]},
            "invalid":{"data":{"type":"posts","id":"missing"}}
          }},
          "included":[{"type":"people","id":"1","lid":"local","attributes":{"name":"Ana"}}]
        }""",
    )
    private val post = document.single()

    @Test
    fun omittedNullAndEmptyRemainDistinctAfterDecoding() {
        for (name in listOf("missing", "linksOnly")) {
            assertSame(Linkage.Omitted, document.related(post, name, people))
        }
        assertSame(Linkage.Null, document.related(post, "editor", people))
        assertEquals(Linkage.Many<Related<Person>>(emptyList()), document.related(post, "empty", people))
    }

    @Test
    fun resolvesLocalIdentityAndKeepsTheOriginalReference() {
        val author = assertIs<Linkage.One<Related<Person>>>(document.related(post, "author", people)).value
        assertEquals("local", author.identifier.lid)
        assertEquals("1", author.included?.resource?.id)
        assertEquals(Person("Ana"), author.included?.attributes)
    }

    @Test
    fun unresolvedReferencesKeepTheirPositionAndMetadata() {
        val rows = assertIs<Linkage.Many<Related<Person>>>(document.related(post, "reviewers", people)).values
        assertEquals(listOf("2", "1"), rows.map { it.identifier.id })
        assertEquals(JsonPrimitive("guest"), rows.first().identifier.meta?.get("role"))
        assertNull(rows.first().included)
        assertEquals("Ana", rows.last().included?.attributes?.name)
        assertEquals(post.references("reviewers"), rows.map { it.identifier })
    }

    @Test
    fun absentTargetStillHasToOneLinkage() {
        val link = assertIs<Linkage.One<Related<Person>>>(document.related(post, "absent", people))
        assertEquals("99", link.value.identifier.id)
        assertNull(link.value.included)
    }

    @Test
    fun mixedTypesAreAvailableThroughRawLinkage() {
        assertFailsWith<IllegalArgumentException> { document.related(post, "mixed", people) }
        assertEquals(Linkage.Many(listOf("people", "posts")), post.linkage("mixed").map { it.type })
    }

    @Test
    fun checksWireTypeEvenWithoutAnIncludedResource() {
        assertFailsWith<IllegalArgumentException> { document.related(post, "invalid", people) }
    }

    @Test
    fun primitiveSerializerReportsAnAttributeShapeError() {
        assertFailsWith<SerializationException> {
            document.related(post, "author", resourceType<Int>("people"))
        }
    }

    @Test
    fun typedFieldsUseTheResourceNameAndDeduplicateProperties() {
        assertEquals(mapOf("fields[people]" to "name"), query { fields(people, Person::name, Person::name) })
        assertEquals(mapOf("fields[people]" to ""), query { fields(people) })
    }
}
