package cc.fraio.placard.core.text

import cc.fraio.placard.core.scheduler.Scheduler
import java.util.Collections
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
) {
    private val cache: MutableMap<String, SkinProfile> = Collections.synchronizedMap(
        object : LinkedHashMap<String, SkinProfile>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SkinProfile>?): Boolean =
                size > maxCacheSize
        },
    )
    private val inflight = ConcurrentHashMap.newKeySet<String>()

    fun resolveOrSchedule(key: String, onResolved: (() -> Unit)? = null): SkinProfile? {
        cache[key]?.let { return it }
        lookupBackend?.lookupImmediate(key)?.let { immediate ->
            cache[key] = immediate
            return immediate
        }
        if (lookupBackend == null || !inflight.add(key)) return null

        scheduler.runAsync {
            try {
                val resolved = parseUuid(key)?.let { lookupBackend.lookupByUuid(it) }
                    ?: lookupBackend.lookupByName(key)
                if (resolved != null) {
                    cache[key] = resolved
                    onResolved?.invoke()
                }
            } finally {
                inflight.remove(key)
            }
        }
        return null
    }

    fun putCached(key: String, profile: SkinProfile) {
        cache[key] = profile
    }

    private fun parseUuid(raw: String): UUID? =
        runCatching { UUID.fromString(raw) }.getOrNull()
}
