package cc.fraio.placard.core.text

import cc.fraio.placard.core.scheduler.Scheduler
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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

    fun resolveOrSchedule(key: String, onResolved: (() -> Unit)? = null): SkinProfile? {
        if (key.isBlank()) return null
        cache[key]?.let { return it }
        lookupBackend?.lookupImmediate(key)?.let { immediate ->
            failedAt.remove(key)
            putBounded(key, immediate)
            return immediate
        }
        val lastFail = failedAt[key]
        if (lastFail != null) {
            if (clockMillis() - lastFail < negativeCacheTtlMillis) {
                return null
            }
            failedAt.remove(key, lastFail)
        }
        val backend = lookupBackend ?: return null
        if (!inflight.add(key)) return null

        try {
            scheduler.runAsync {
                try {
                    val resolved = runCatching {
                        parseUuid(key)?.let { backend.lookupByUuid(it) }
                            ?: backend.lookupByName(key)
                    }.getOrNull()
                    if (resolved != null) {
                        failedAt.remove(key)
                        putBounded(key, resolved)
                        onResolved?.invoke()
                    } else {
                        recordFailure(key)
                    }
                } finally {
                    inflight.remove(key)
                }
            }
        } catch (t: Throwable) {
            inflight.remove(key)
            throw t
        }
        return null
    }

    fun putCached(key: String, profile: SkinProfile) {
        failedAt.remove(key)
        putBounded(key, profile)
    }

    private fun putBounded(key: String, profile: SkinProfile) {
        if (cache.size >= maxCacheSize) {
            cache.clear()
        }
        cache[key] = profile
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

    private fun parseUuid(raw: String): UUID? =
        runCatching { UUID.fromString(raw) }.getOrNull()
}
