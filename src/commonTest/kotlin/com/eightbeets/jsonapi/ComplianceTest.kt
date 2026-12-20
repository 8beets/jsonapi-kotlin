package com.eightbeets.jsonapi

import kotlin.test.Test
import kotlin.test.assertFailsWith

class ComplianceTest {
    @Test
    fun memberNamesAndNestedAttributes() {
        for (name in listOf("ø", "one two", "key_2", "2010-12")) checkName(name)
        for (name in listOf("", "_a", "a-", "a.b", "a+b", "a/b", "a:", "a\n")) {
            assertFailsWith<IllegalArgumentException>(name) { checkName(name) }
        }
        Validation.Strict.validate("""{"data":{"type":"a","id":"1","attributes":{"x":[{"ok":1}]}}}""")
        for (field in listOf("links", "relationships", "a.b")) {
            assertFailsWith<IllegalArgumentException> {
                Validation.Strict.validate("""{"data":{"type":"a","id":"1","attributes":{"x":[{"$field":1}]}}}""")
            }
        }
    }

    @Test
    fun linkageOnlyAcceptsIdentifiersWithConsistentAliases() {
        fun validate(value: String) = Validation.Strict.validate(
            """{"data":{
          "type":"a","id":"1","lid":"x","relationships":{"r":{"data":$value}}}}""",
        )
        validate("""{"type":"a","id":"1","lid":"x","ext:rank":1,"meta":{}}""")
        validate("""{"type":"a","lid":"unresolved"}""")
        validate("""{"type":"a","id":"missing"}""")
        for (bad in listOf(
            """{"type":"a","id":"1","lid":"z"}""",
            """{"type":"a","id":"2","lid":"x"}""",
            """{"type":"a","id":"2","meta":1}""",
            """{"type":"a","id":"2","attributes":{}}""",
            """[{"type":"a","lid":"x"},{"type":"a","id":"1"}]""",
            """{"type":"a.b","id":"1"}""",
        )) {
            assertFailsWith<IllegalArgumentException>(bad) { validate(bad) }
        }
    }
}
