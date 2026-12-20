package com.eightbeets.jsonapi

import io.ktor.http.HttpHeaders
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A credential sent with every request. Use one instance per signed-in account.
 *
 * When a GET is rejected with 401, the client calls the refresh function and retries once.
 * The refresh function must publish the new credential before it returns, and needs its own
 * HTTP client because credential access is serialized.
 */
public sealed class Auth(private val token: suspend () -> String, private val refresh: (suspend () -> Unit)?) {
    internal abstract val header: String

    internal open fun format(value: String): String = value

    private val mutex = Mutex()
    private var last: Credential? = null

    internal class Credential(val header: String, val token: String, val value: String) {
        val identity = Any()
    }

    private suspend fun read(): Credential {
        val value = token()
        require(value.isNotBlank()) { "Missing credential" }
        return last?.takeIf { it.token == value } ?: Credential(header, value, format(value)).also { last = it }
    }

    internal suspend fun current() = mutex.withLock { read() }

    internal suspend fun renew(rejected: Credential): Credential? = mutex.withLock {
        val update = refresh ?: return@withLock null
        val current = read()
        if (current === rejected) {
            update()
            last = null
            read().takeIf { it.token != rejected.token }
        } else {
            current.takeIf { it.token != rejected.token }
        }
    }
}

/**
 * Sends `Authorization: Bearer <token>`.
 *
 * @param token returns the current token
 * @param refresh replaces a rejected token, or null if it cannot be renewed
 */
public class BearerAuth(token: suspend () -> String, refresh: (suspend () -> Unit)? = null) : Auth(token, refresh) {
    /** Use a fixed [token]. */
    public constructor(token: String) : this({ token })

    override val header: String get() = HttpHeaders.Authorization

    override fun format(value: String) = "Bearer $value"
}

/**
 * Sends the credential unchanged in a header of your choice, for API keys and other schemes.
 *
 * @param name the header name, for example `X-Api-Key`
 * @param value returns the current header value
 * @param refresh replaces a rejected value, or null if it cannot be renewed
 */
public class HeaderAuth(name: String, value: suspend () -> String, refresh: (suspend () -> Unit)? = null) :
    Auth(value, refresh) {
    /** Send a fixed [value]. */
    public constructor(name: String, value: String) : this(name, { value })

    init {
        HttpHeaders.checkHeaderName(name)
    }

    override val header: String = name
}
