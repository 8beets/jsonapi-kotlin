package com.eightbeets.jsonapi

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Each case has an independent seed so failures can be reproduced on every target. */
class DocumentPropertiesTest {
    private val alphabet = listOf("0", "1", " ", "é", "茶", "📰", "/", "?", "%", "\\", "\"")

    private fun Random.opaqueId() = buildString {
        repeat(nextInt(1, 16)) { append(alphabet.random(this@opaqueId)) }
    }

    @Test
    fun shuffledInclusionsPreserveLinkageOrderAndOpaqueIdentities() {
        repeat(128) { seed ->
            val random = Random(seed)
            val rows = List(random.nextInt(1, 12)) { i ->
                val key = "$i-${random.opaqueId()}"
                Resource("people", key, lid = key)
            }
            val refs = rows.map {
                if (random.nextBoolean()) {
                    ResourceIdentifier(
                        it.type,
                        it.id,
                    )
                } else {
                    ResourceIdentifier(it.type, lid = it.lid)
                }
            }
            val data = json.encodeToJsonElement(refs)
            val primary = Resource("posts", "1", relationships = mapOf("authors" to Relationship(data)))
            val document = Document(data = json.encodeToJsonElement(primary), included = rows.shuffled(random))
            val encoded = json.encodeToString(document)
            Validation.Strict.validate(encoded)
            val decoded = json.decodeFromString<Document>(encoded)
            assertEquals(rows, decoded.related(decoded.single(), "authors"), "seed=$seed")
            assertEquals(refs, decoded.single().references("authors"), "seed=$seed")
            val duplicate = Document(data = document.data, included = rows + rows.random(random))
            assertFailsWith<IllegalArgumentException>("seed=$seed") {
                Validation.Strict.validate(json.encodeToString(duplicate))
            }
        }
    }

    @Test
    fun relationshipRoundTripsDistinguishAbsentNullEmptyAndSingleton() {
        repeat(128) { seed ->
            val id = ResourceIdentifier("articles", Random(seed).opaqueId())
            val one = json.encodeToJsonElement(id)
            for (data in listOf(null, JsonNull, JsonArray(emptyList()), one, JsonArray(listOf(one)))) {
                val value = Relationship(data, links = mapOf("self" to Link("/relationships/article")))
                val decoded = json.decodeFromString<Relationship>(json.encodeToString(value))
                assertEquals(value, decoded, "seed=$seed data=$data")
            }
        }
    }
}
