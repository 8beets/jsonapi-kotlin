package com.eightbeets.jsonapi

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Entries always require revalidation. Byte weights are decoded HTTP payload sizes. */
internal class RevalidationCache(private val capacity: Int, private val maxBytes: Int) {
    init {
        require(capacity > 0 && maxBytes > 0)
    }

    class Entry(val tag: String, val document: Document, val bytes: Int)
    class Response(val result: ApiResult, val entry: Entry?)
    private class Flight(val task: Deferred<ApiResult>, var readers: Int = 0)

    private val job = SupervisorJob()
    private val mutex = Mutex()
    private val entries = linkedMapOf<String, Entry>()
    private val flights = mutableMapOf<String, Flight>()
    private var owner: Any? = null
    private var bytes = 0L

    suspend fun read(key: String, identity: Any, load: suspend (Entry?) -> Response): ApiResult {
        val scope = CoroutineScope(currentCoroutineContext() + job)
        val flight = mutex.withLock {
            if (owner !== identity) {
                clear()
                owner = identity
            }
            val active = flights[key]?.takeUnless { it.task.isCompleted }
            val current = active ?: start(scope, key, load)
            current.readers++
            current
        }
        try {
            return flight.task.await()
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    if (--flight.readers == 0) {
                        if (flights[key] === flight) flights.remove(key)
                        flight.task.cancel()
                    }
                }
            }
        }
    }

    private fun start(scope: CoroutineScope, key: String, load: suspend (Entry?) -> Response): Flight {
        val previous = entries[key]
        val task = scope.async(start = CoroutineStart.LAZY) {
            val response = load(previous)
            mutex.withLock {
                // A write or account change may have detached this request.
                if (flights[key]?.task === coroutineContext[Job]) store(key, response.entry)
            }
            response.result
        }
        return Flight(task).also { flights[key] = it }
    }

    private fun remove(key: String) {
        bytes -= entries.remove(key)?.bytes ?: 0
    }

    private fun store(key: String, entry: Entry?) {
        remove(key)
        if (entry == null || entry.bytes > maxBytes) return
        entries[key] = entry
        bytes += entry.bytes
        while (entries.size > capacity || bytes > maxBytes) remove(entries.keys.first())
    }

    private fun clear() {
        flights.clear()
        entries.clear()
        bytes = 0
    }

    suspend fun invalidate() = mutex.withLock { clear() }

    suspend fun written(url: String) = mutex.withLock {
        // Detach pre-write reads even across endpoints (e.g. article state and item lists).
        flights.clear()
        val target = url.substringBefore('?').trimEnd('/')
        for (key in entries.keys.toList()) {
            val path = key.substringBefore('?').trimEnd('/')
            if (path == target || path.startsWith("$target/") || target.startsWith("$path/")) remove(key)
        }
    }

    fun close() = job.cancel()
}
