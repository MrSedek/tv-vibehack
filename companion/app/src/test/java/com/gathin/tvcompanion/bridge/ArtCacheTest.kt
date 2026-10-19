package com.gathin.tvcompanion.bridge

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtCacheTest {
    private val cache = ArtCache()
    private val jpeg = byteArrayOf(1, 2, 3)
    private var asks = 0
    private val asked: () -> Boolean = { asks++; true }

    @Test fun cachedCoverComesWithoutAsking() = runBlocking {
        cache.put("a", jpeg)
        assertArrayEquals(jpeg, cache.get("a", 50, asked)); assertEquals(0, asks)
    }
    @Test fun missingCoverIsAskedForOnceForEveryoneWaiting() = runBlocking {
        val one = async(start = CoroutineStart.UNDISPATCHED) { cache.get("a", 5_000, asked) }
        val two = async(start = CoroutineStart.UNDISPATCHED) { cache.get("a", 5_000, asked) }
        cache.put("a", jpeg)
        assertArrayEquals(jpeg, one.await()); assertArrayEquals(jpeg, two.await()); assertEquals(1, asks)
    }
    @Test fun noAnswerGivesNullAndTheNextCallAsksAgain() = runBlocking {
        assertNull(cache.get("a", 20, asked))
        assertNull(cache.get("a", 20, asked))
        assertEquals(2, asks)
    }
    @Test(timeout = 5_000) fun requestThatCannotGoOutGivesNullAtOnce() = runBlocking {
        assertNull(cache.get("a", 60_000) { asks++; false })
        assertEquals(1, asks)
    }
    @Test fun aLaterWaiterStillGetsTheCoverAfterTheFirstGaveUp() = runBlocking {
        val first = async(start = CoroutineStart.UNDISPATCHED) { cache.get("a", 20, asked) }
        val later = async(start = CoroutineStart.UNDISPATCHED) { cache.get("a", 5_000, asked) }
        assertNull(first.await())
        cache.put("a", jpeg)
        assertArrayEquals(jpeg, later.await()); assertEquals(1, asks)
    }
    @Test fun keepsTheSixtyFourLastUsed() = runBlocking {
        for (i in 0 until 64) cache.put("$i", jpeg)
        cache.get("0", 20, asked)
        cache.put("64", jpeg)
        assertArrayEquals(jpeg, cache.get("0", 20, asked)); assertEquals(0, asks)
        assertNull(cache.get("1", 20, asked)); assertEquals(1, asks)
    }
}
