package com.eightbeets.jsonapi

import kotlin.test.Test
import kotlin.test.assertFailsWith

class ValidationTest {
    @Test
    fun acceptsEmptyCollectionsNullAndMetadata() {
        for (body in listOf(
            """{"data":[]}""",
            """{"data":null}""",
            """{"meta":{}}""",
            """{"errors":[{"detail":"Unavailable"}]}""",
        )) {
            Validation.Strict.validate(body)
        }
    }

    @Test
    fun rejectsInvalidEnvelopesAndErrors() {
        for (body in listOf(
            "{}",
            """{"meta":false}""",
            """{"data":null,"errors":[]}""",
            """{"meta":{},"included":[]}""",
            """{"errors":[{}]}""",
            """{"data":{"type":"items"}}""",
        )) {
            assertFailsWith<IllegalArgumentException>(body) { Validation.Strict.validate(body) }
        }
    }

    @Test
    fun rejectsInvalidFieldsAndLinkage() {
        for (fields in listOf(
            """"attributes":{"id":"a"}""",
            """"attributes":{"author":"a"},"relationships":{"author":{"data":null}}""",
            """"relationships":{"author":{}}""",
            """"relationships":{"author":{"data":{"type":"people"}}}""",
            """"relationships":{"tags":{"data":[{"type":"tags","id":"a"},{"type":"tags","id":"a"}]}}""",
        )) {
            val body = """{"data":{"type":"items","id":"a",$fields}}"""
            assertFailsWith<IllegalArgumentException>(fields) { Validation.Strict.validate(body) }
        }
    }

    @Test
    fun sparseModeStillRejectsDuplicateIdentities() {
        for (key in listOf("id", "lid")) {
            val row = """{"type":"items","$key":"a"}"""
            for (mode in Validation.entries) {
                assertFailsWith<IllegalArgumentException> { mode.validate("""{"data":[$row,$row]}""") }
                assertFailsWith<IllegalArgumentException> { mode.validate("""{"data":$row,"included":[$row]}""") }
            }
        }
    }
}
