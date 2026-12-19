package com.ethosprotocol

import android.content.Context
import com.ethosprotocol.api.CacheTelemetry
import com.ethosprotocol.api.OfflineCache
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class OfflineCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun resetTelemetry() {
        CacheTelemetry.reset()
    }

    private fun newCache(): OfflineCache {
        val context: Context = mockk()
        every { context.cacheDir } returns tempFolder.root
        return OfflineCache(context)
    }

    // Mirrors OfflineCache's own private String.sha256() exactly, so tests can locate the
    // on-disk file for a given cache key without needing access to that private member.
    private fun cacheFileFor(key: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        val fileName = digest.joinToString("") { "%02x".format(it) }
        return File(File(tempFolder.root, "ttl_offline"), fileName)
    }

    @Test
    fun `save then load returns the original payload`() {
        val cache = newCache()

        cache.save("/vaults", "{\"a\":1}")
        val loaded = cache.load("/vaults")

        assertEquals("{\"a\":1}", loaded?.data)
    }

    @Test
    fun `load returns null for a key that was never saved`() {
        assertNull(newCache().load("/missing"))
    }

    @Test
    fun `save records a timestamp close to the write time`() {
        val cache = newCache()

        val before = System.currentTimeMillis()
        cache.save("/vaults", "{}")
        val after = System.currentTimeMillis()
        val loaded = cache.load("/vaults")!!

        assertTrue(loaded.timestamp in before..after)
    }

    @Test
    fun `distinct keys are cached independently`() {
        val cache = newCache()

        cache.save("/vaults", "{\"list\":[]}")
        cache.save("/vaults/v1", "{\"id\":\"v1\"}")

        assertEquals("{\"list\":[]}", cache.load("/vaults")?.data)
        assertEquals("{\"id\":\"v1\"}", cache.load("/vaults/v1")?.data)
    }

    @Test
    fun `evicts the least recently used entry once the byte cap is exceeded`() {
        val payload = "x".repeat(100)
        // Each envelope on disk is ~137 bytes (13-digit timestamp + JSON overhead + payload).
        // 320 comfortably fits two entries (~274 bytes) but not three (~411 bytes), so eviction
        // is only forced by the third save below.
        val cache = newCache().apply { maxCacheBytes = 320 }

        cache.save("/a", payload)
        cache.save("/b", payload)
        cache.load("/a") // touch "a" so "b" becomes the least recently used
        cache.save("/c", payload) // should evict "b", not "a"

        assertNotNull("most-recently-used entry should survive eviction", cache.load("/a"))
        assertNull("least-recently-used entry should be evicted", cache.load("/b"))
        assertNotNull("newest entry should survive eviction", cache.load("/c"))
    }

    @Test
    fun `never evicts while under the byte cap`() {
        val cache = newCache().apply { maxCacheBytes = OfflineCache.DEFAULT_MAX_CACHE_BYTES }

        cache.save("/a", "small")
        cache.save("/b", "small")
        cache.save("/c", "small")

        assertNotNull(cache.load("/a"))
        assertNotNull(cache.load("/b"))
        assertNotNull(cache.load("/c"))
    }

    @Test
    fun `clear removes every cached entry`() {
        val cache = newCache()
        cache.save("/a", "{}")
        cache.save("/b", "{}")

        cache.clear()

        assertNull(cache.load("/a"))
        assertNull(cache.load("/b"))
    }

    @Test
    fun `concurrent reads and writes do not corrupt cache entries`() {
        val cache = newCache()
        val iterations = 50
        val latch = CountDownLatch(2)
        var writeException: Throwable? = null
        var readException: Throwable? = null

        val writer = Thread {
            try {
                repeat(iterations) { i -> cache.save("/vaults", "{\"i\":$i}") }
            } catch (e: Throwable) { writeException = e }
            finally { latch.countDown() }
        }
        val reader = Thread {
            try {
                repeat(iterations) { cache.load("/vaults") }
            } catch (e: Throwable) { readException = e }
            finally { latch.countDown() }
        }

        writer.start(); reader.start()
        assertTrue("threads did not finish in time", latch.await(10, TimeUnit.SECONDS))
        assertNull("writer threw: $writeException", writeException)
        assertNull("reader threw: $readException", readException)
        // Final state must be a valid cache entry (not a torn write)
        val result = cache.load("/vaults")
        assertNotNull("cache should have an entry after concurrent writes", result)
    }

    @Test
    fun `returns null when cache exceeds maxAgeMs`() {
        val cache = newCache()
        cache.maxAgeMs = 100 // 100ms TTL

        cache.save("/vaults", "{}")
        assertNotNull("fresh cache should be available immediately", cache.load("/vaults"))

        Thread.sleep(150) // Wait for cache to expire

        assertNull("expired cache should be refused", cache.load("/vaults"))
    }

    @Test
    fun `respects aggressiveTtlMs when set`() {
        val cache = newCache()
        cache.maxAgeMs = 10_000 // 10 seconds
        cache.aggressiveTtlMs = 100 // 100ms aggressive TTL

        cache.save("/vaults", "{}")
        assertNotNull("fresh cache should be available immediately", cache.load("/vaults"))

        Thread.sleep(150) // Wait for aggressive TTL to expire

        assertNull("cache expired by aggressive TTL should be refused", cache.load("/vaults"))
    }

    @Test
    fun `cleanupExpiredEntries removes stale cache on startup`() {
        val cache = newCache()
        cache.maxAgeMs = 100

        cache.save("/old", "{}")
        Thread.sleep(150) // Make entry expire

        // Create a new cache instance (simulating app startup)
        val newCache = newCache().apply { maxAgeMs = 100 }

        // Expired entry should have been cleaned up during init
        assertNull("expired entry should be cleaned up on startup", newCache.load("/old"))
    }

    @Test
    fun `invalidate removes cache entry for manual refresh`() {
        val cache = newCache()

        cache.save("/vaults", "{\"list\":[]}")
        assertNotNull("cache should exist before invalidation", cache.load("/vaults"))

        cache.invalidate("/vaults")

        assertNull("cache should be removed after invalidation", cache.load("/vaults"))
    }

    // ── corrupt entries (#926) ──────────────────────────────────────────────

    @Test
    fun `corrupt entry is deleted after one read`() {
        val cache = newCache()
        val key = "/vaults"
        cache.save(key, "{}")
        val file = cacheFileFor(key)
        assertTrue("fixture file should exist before corrupting it", file.exists())
        file.writeText("not valid json at all")

        val loaded = cache.load(key)

        assertNull("corrupt entry should still report as a miss to the caller", loaded)
        assertFalse("corrupt file should be deleted after the failed read", file.exists())
    }

    @Test
    fun `corrupt entry is not re-parsed on a second read`() {
        val cache = newCache()
        val key = "/vaults"
        cache.save(key, "{}")
        cacheFileFor(key).writeText("not valid json at all")

        cache.load(key) // first read deletes the corrupt file
        val secondRead = cache.load(key) // second read: no file at all, plain miss

        assertNull(secondRead)
        assertEquals(1L, CacheTelemetry.corrupt)
        assertEquals(1L, CacheTelemetry.misses)
    }

    @Test
    fun `corrupt entry is recorded on a counter separate from a genuine miss`() {
        val cache = newCache()
        val key = "/vaults"
        cache.save(key, "{}")
        cacheFileFor(key).writeText("not valid json at all")

        cache.load(key)

        assertEquals(1L, CacheTelemetry.corrupt)
        assertEquals(0L, CacheTelemetry.misses)
    }

    @Test
    fun `isCachedAtStale returns true only when entry exceeds both TTLs`() {
        val cache = newCache()
        cache.maxAgeMs = 10_000
        cache.aggressiveTtlMs = 100

        val now = System.currentTimeMillis()
        val twoHoursAgo = now - (2 * 60 * 60 * 1000)

        assertTrue("entry older than aggressiveTtlMs should be stale", cache.isCachedAtStale(now - 150))
        assertTrue("entry older than maxAgeMs should be stale", cache.isCachedAtStale(now - 11_000))
        assertFalse("entry younger than both TTLs should not be stale", cache.isCachedAtStale(now - 50))
    }
}
