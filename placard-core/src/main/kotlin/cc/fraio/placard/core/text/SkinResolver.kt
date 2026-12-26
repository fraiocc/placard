package cc.fraio.placard.core.text

import cc.fraio.placard.core.scheduler.Scheduler
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class SkinProfile(
    val name: String?,
    val uuid: UUID?,
    val textureValue: String?,
    val textureSignature: String? = null,
)

interface SkinLookupBackend {
    fun lookupImmediate(key: String): SkinProfile? = null
    fun lookupByName(name: String): SkinProfile?
    fun lookupByUuid(uuid: UUID): SkinProfile?
}

class SkinResolver(
    private val scheduler: Scheduler,
    private val lookupBackend: SkinLookupBackend?,
    maxCacheSize: Int = 512,
    private val negativeCacheTtlMillis: Long = 60_000L,
    private val clockMillis: () -> Long = System::currentTimeMillis,
) {
    private val maxCacheSize: Int = maxCacheSize.coerceAtLeast(16)
    private val cache = ConcurrentHashMap<String, SkinProfile>(64)
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val inflight = ConcurrentHashMap.newKeySet<String>()
    private val versionCounter = AtomicLong(0L)

    fun version(): Long = versionCounter.get()

    fun cached(key: String): SkinProfile? {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return null
        return cache[trimmed.lowercase()]
    }

    fun isPendingOrFailed(key: String): Boolean {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return true
        val cacheKey = trimmed.lowercase()
        if (lookupBackend == null) return true
        if (cacheKey in inflight) return true
        val lastFail = failedAt[cacheKey] ?: return false
        return clockMillis() - lastFail < negativeCacheTtlMillis
    }

    fun resolveOrSchedule(key: String, onResolved: (() -> Unit)? = null): SkinProfile? {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return null
        val cacheKey = trimmed.lowercase()
        cache[cacheKey]?.let { return it }
        lookupBackend?.lookupImmediate(trimmed)?.let { immediate ->
            failedAt.remove(cacheKey)
            putBounded(cacheKey, immediate)
            return immediate
        }
        val lastFail = failedAt[cacheKey]
        if (lastFail != null) {
            if (clockMillis() - lastFail < negativeCacheTtlMillis) {
                return null
            }
            failedAt.remove(cacheKey, lastFail)
        }
        val backend = lookupBackend ?: return null
        if (!inflight.add(cacheKey)) return null

        try {
            scheduler.runAsync {
                try {
                    val resolved = runCatching {
                        parseUuid(trimmed)?.let { backend.lookupByUuid(it) }
                            ?: backend.lookupByName(trimmed)
                    }.getOrNull()
                    if (resolved != null) {
                        failedAt.remove(cacheKey)
                        putBounded(cacheKey, resolved)
                        onResolved?.invoke()
                    } else {
                        recordFailure(cacheKey)
                    }
                } finally {
                    inflight.remove(cacheKey)
                }
            }
        } catch (t: Throwable) {
            inflight.remove(cacheKey)
            throw t
        }
        return null
    }

    fun putCached(key: String, profile: SkinProfile) {
        val cacheKey = key.trim().lowercase()
        if (cacheKey.isEmpty()) return
        failedAt.remove(cacheKey)
        putBounded(cacheKey, profile)
    }

    private fun putBounded(key: String, profile: SkinProfile) {
        if (cache.size >= maxCacheSize) {
            cache.clear()
        }
        cache[key] = profile
        versionCounter.incrementAndGet()
    }

    private fun recordFailure(key: String) {
        val now = clockMillis()
        if (failedAt.size >= maxCacheSize) {
            failedAt.entries.removeIf { now - it.value >= negativeCacheTtlMillis }
            if (failedAt.size >= maxCacheSize) {
                failedAt.clear()
            }
        }
        failedAt[key] = now
    }

    private fun parseUuid(raw: String): UUID? {
        if (raw.length != 36 || raw[8] != '-' || raw[13] != '-' || raw[18] != '-' || raw[23] != '-') {
            return null
        }
        return runCatching { UUID.fromString(raw) }.getOrNull()
    }
}
