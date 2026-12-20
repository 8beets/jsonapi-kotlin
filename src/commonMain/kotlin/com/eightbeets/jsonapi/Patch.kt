package com.eightbeets.jsonapi

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.serializer
import kotlin.reflect.KProperty1

/** Only explicitly assigned attributes are sent. A nullable field can be set to null. */
@JsonApiDsl
public class Patch<T> internal constructor(private val serializer: KSerializer<T>) {
    private val changes = mutableMapOf<String, JsonElement>()

    /** Choose the attribute to change. Pass [wireName] for a property renamed with `@SerialName`. */
    public inline fun <reified V> field(property: KProperty1<T, V>, wireName: String = property.name): PatchField<V> =
        field(wireName, serializer<V>())

    @PublishedApi
    internal fun <V> field(name: String, codec: KSerializer<V>): PatchField<V> {
        checkName(name)
        val index = serializer.descriptor.getElementIndex(name)
        require(name != "id" && name != "type" && index >= 0) {
            "Unknown or reserved attribute $name"
        }
        require(serializer.descriptor.getElementDescriptor(index) == codec.descriptor) {
            "Serializer does not match attribute $name"
        }
        return PatchField { changes[name] = json.encodeToJsonElement(codec, it) }
    }

    internal fun attributes(): JsonObject {
        require(changes.isNotEmpty()) { "PATCH requires at least one changed attribute" }
        return JsonObject(changes.toMap())
    }
}

/** An attribute that accepts only values of its own type. */
public class PatchField<V> internal constructor(private val assign: (V) -> Unit) {
    /** Send [value] for this attribute. */
    public infix fun set(value: V): Unit = assign(value)
}

/** Send null for this attribute. */
public fun <V> PatchField<V?>.clear(): Unit = set(null)
