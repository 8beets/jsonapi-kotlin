package com.eightbeets.jsonapi

import kotlin.test.Test
import kotlin.test.assertEquals

class ResourceIdentifierTest {
    @Test
    fun compoundDocumentKeysPreserveTypeAndOpaqueId() {
        val included = setOf(
            ResourceIdentifier("articles", "01"),
            ResourceIdentifier("articles", "1"),
            ResourceIdentifier("items", "1"),
            ResourceIdentifier("articles", "01"),
        )
        assertEquals(3, included.size)
    }
}
