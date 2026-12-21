package com.eightbeets.jsonapi

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.request
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

/** Turns HTTP responses into [ApiResult]s, applying [validation] and [negotiation]. */
internal class ResponseDecoder(private val validation: Validation?, private val negotiation: Negotiation) {
    /** Decode [response], reading its body unless [bytes] already holds it. */
    suspend fun decode(verb: HttpMethod, response: HttpResponse, bytes: ByteArray? = null): ApiResult {
        val body = when {
            response.status == HttpStatusCode.NoContent -> ""
            bytes != null -> bytes.decodeToString()
            else -> response.bodyAsText()
        }
        return fromServer { interpret(verb, response, body) }
    }

    private fun interpret(verb: HttpMethod, response: HttpResponse, body: String): ApiResult {
        val status = response.status
        if (validation != null) checkStatus(verb, status)
        val location = response.headers[HttpHeaders.Location]
        return when {
            status == HttpStatusCode.NoContent -> ApiResult.NoContent
            status == HttpStatusCode.Accepted && body.isEmpty() -> ApiResult.Accepted(null, location)
            !status.isSuccess() -> failure(response, body)
            else -> success(response, body, location)
        }
    }

    private fun failure(response: HttpResponse, body: String): ApiResult.Failure {
        val type = response.contentType()
        val error = if (validation != null && type.isJsonApi()) {
            negotiation.checkResponse(type)
            validation.decodeFailure(json.parseToJsonElement(body).jsonObject)
        } else {
            decodeErrors(body)
        }
        val retryAfter = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull()
        return ApiResult.Failure(ApiException(response.status.value, error.errors, retryAfter, error))
    }

    private fun success(response: HttpResponse, body: String, location: String?): ApiResult {
        val type = response.contentType()
        if (validation != null) protocol(type.isJsonApi()) { "Unexpected media type $type" }
        negotiation.checkResponse(type)
        val document = decodeDocument(body, type?.parameter("ext") != null)
            .received(response.request.url.toString())
        return when (response.status) {
            HttpStatusCode.Accepted -> ApiResult.Accepted(document, location)
            HttpStatusCode.Created -> created(document, location)
            else -> ApiResult.Ok(document)
        }
    }

    private fun created(document: Document, location: String?): ApiResult.Created {
        val self = document.resources.singleOrNull()?.links?.get("self")?.href
        if (validation != null && self != null && location != null) {
            protocol(self == location) { "Location and resource self link disagree" }
        }
        return ApiResult.Created(document, location)
    }

    private fun decodeDocument(body: String, extended: Boolean): Document {
        if (validation == null && !extended) return json.decodeFromString<Document>(body)
        val root = json.parseToJsonElement(body).jsonObject
        val document = validation?.decodeSuccess(root, extended) ?: json.decodeFromJsonElement<Document>(root)
        return if (extended) document.received("", JsonObject(root.filterKeys(extension::matches)), root) else document
    }

    private fun ContentType?.isJsonApi() = this?.withoutParameters() == negotiation.mediaType.withoutParameters()
}

private fun decodeErrors(body: String): ErrorDocument = try {
    json.decodeFromString<ErrorDocument>(body)
} catch (_: SerializationException) {
    ErrorDocument() // A proxy can return HTML instead of a JSON:API error.
}
