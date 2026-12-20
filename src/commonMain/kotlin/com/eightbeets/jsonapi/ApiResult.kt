package com.eightbeets.jsonapi

import dev.drewhamilton.poko.Poko
/** HTTP outcomes only. Cancellation, transport and protocol failures still throw. */
public sealed interface ApiResult {
    /**
     * HTTP 200, or another success without a more specific result.
     *
     * @property document the response document
     */
    @Poko public class Ok(public val document: Document) : ApiResult

    /**
     * HTTP 201.
     *
     * @property document the response document
     * @property location the unmodified `Location` header
     */
    @Poko public class Created(public val document: Document, public val location: String?) : ApiResult

    /**
     * HTTP 202. The server has not finished processing the write.
     *
     * @property document the response document, if there was a body
     * @property location the unmodified `Location` header
     */
    @Poko public class Accepted(public val document: Document?, public val location: String?) : ApiResult

    /** HTTP 204. */
    public data object NoContent : ApiResult

    /**
     * Any unsuccessful HTTP status.
     *
     * @property error the status and parsed errors
     */
    @Poko public class Failure(public val error: ApiException) : ApiResult
}

/** Return the document, or null when the response had none. Throws the [ApiException] of a failure. */
public fun ApiResult.documentOrThrow(): Document? = when (this) {
    is ApiResult.Ok -> document
    is ApiResult.Created -> document
    is ApiResult.Accepted -> document
    ApiResult.NoContent -> null
    is ApiResult.Failure -> throw error
}
