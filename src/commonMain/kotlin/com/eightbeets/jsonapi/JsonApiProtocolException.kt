package com.eightbeets.jsonapi

/**
 * The server broke the JSON:API specification or the HTTP rules this client relies on, for example with a malformed
 * document, an unexpected status, a mismatched identity or an unsolicited `304`.
 *
 * It extends [IllegalArgumentException], like kotlinx.serialization's `SerializationException`, so existing handlers
 * keep working. Catch it before [IllegalArgumentException] to tell a faulty server from a mistake in your own call.
 */
public class JsonApiProtocolException(message: String, cause: Throwable? = null) :
    IllegalArgumentException(message, cause)

/** Throw [JsonApiProtocolException] unless the server's response satisfies [value]. */
internal inline fun protocol(value: Boolean, message: () -> String) {
    if (!value) throw JsonApiProtocolException(message())
}

/** Report every failed check on a server response, including decoding errors, as [JsonApiProtocolException]. */
internal inline fun <T> fromServer(block: () -> T): T = try {
    block()
} catch (e: JsonApiProtocolException) {
    throw e
} catch (e: IllegalArgumentException) {
    throw JsonApiProtocolException(e.message ?: "Invalid JSON:API response", e)
}
