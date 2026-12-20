package com.eightbeets.jsonapi

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertSame

class RevalidationCacheTest {
    @Test
    fun cancellingLastReaderStopsLoadAndAllowsFreshRequest() = runTest {
        val cache = RevalidationCache(2, 1024)
        val owner = Any()
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        try {
            val reader = launch {
                cache.read("items", owner) {
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        stopped.complete(Unit)
                    }
                }
            }
            started.await()
            reader.cancelAndJoin()
            stopped.await()
            val result = cache.read("items", owner) { previous ->
                assertNull(previous)
                RevalidationCache.Response(ApiResult.NoContent, null)
            }
            assertSame(ApiResult.NoContent, result)
        } finally {
            cache.close()
        }
    }
}
