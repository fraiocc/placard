package cc.fraio.placard.core.viewer

import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.api.viewer.ViewerRegistry
import cc.fraio.placard.api.viewer.ViewerSession
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class ViewerSessionImpl(
    override val uuid: UUID,
    override val name: String,
    override val capabilities: ViewerCapabilities,
) : ViewerSession {
    val nameLower: String = name.lowercase()
    val namePlaceholderValue: PlaceholderValue = PlaceholderValue(name)

    @Volatile
    override var activeProfile: Profile? = null

    @Volatile
    override var profileOverride: String? = null

    @Volatile
    var persistedProfileOverride: String? = null

    @Volatile
    var settingsLoaded: Boolean = false

    private val disabledBits = AtomicInteger(0)
    private val persistedDisabledBits = AtomicInteger(0)
    private val dirtyBits = AtomicInteger(0)

    private val extraDisabled = AtomicReference<MutableSet<String>?>(null)
    private val persistedExtraDisabled = AtomicReference<MutableSet<String>?>(null)
    private val extraDirty = AtomicReference<MutableSet<String>?>(null)

    private fun getOrCreateSet(ref: AtomicReference<MutableSet<String>?>): MutableSet<String> {
        ref.get()?.let { return it }
        val created = ConcurrentHashMap.newKeySet<String>()
        return if (ref.compareAndSet(null, created)) created else ref.get() ?: created
    }

    private val entityLock = Any()
    private var trackedEntities: IntArray? = null
    private var trackedCount: Int = 0

    override fun isSurfaceEnabled(surfaceId: String): Boolean {
        val bit = surfaceBit(surfaceId)
        if (bit != 0) return (disabledBits.get() and bit) == 0
        return extraDisabled.get()?.contains(surfaceId) != true
    }

    fun setSurfaceEnabled(surfaceId: String, enabled: Boolean, persist: Boolean = false) {
        updateSurfaceBits(surfaceId, enabled, disabledBits, isPersisted = false)
        if (persist) {
            updateSurfaceBits(surfaceId, enabled, persistedDisabledBits, isPersisted = true)
        }
    }

    private fun updateSurfaceBits(surfaceId: String, enabled: Boolean, bits: AtomicInteger, isPersisted: Boolean) {
        val bit = surfaceBit(surfaceId)
        if (bit != 0) {
            if (enabled) {
                if ((bits.get() and bit) == 0) return
                bits.getAndUpdate { it and bit.inv() }
            } else {
                if ((bits.get() and bit) != 0) return
                bits.getAndUpdate { it or bit }
            }
            return
        }
        if (enabled) {
            if (isPersisted) persistedExtraDisabled.get()?.remove(surfaceId) else extraDisabled.get()?.remove(surfaceId)
        } else {
            val set = getOrCreateSet(if (isPersisted) persistedExtraDisabled else extraDisabled)
            set.add(surfaceId)
        }
    }

    fun disabledSurfacesSnapshot(): Set<String> = snapshotDisabled(disabledBits.get(), extraDisabled.get())

    fun persistedDisabledSurfacesSnapshot(): Set<String> = snapshotDisabled(persistedDisabledBits.get(), persistedExtraDisabled.get())

    private fun snapshotDisabled(bits: Int, extra: MutableSet<String>?): Set<String> {
        if (bits == 0 && (extra == null || extra.isEmpty())) return emptySet()
        val result = HashSet<String>(4)
        for (i in BUILTIN_SURFACES.indices) {
            if ((bits and (1 shl i)) != 0) result.add(BUILTIN_SURFACES[i])
        }
        if (extra != null) result.addAll(extra)
        return result
    }

    override fun markDirty(surfaceId: String) {
        val bit = surfaceBit(surfaceId)
        if (bit != 0) {
            if ((dirtyBits.get() and bit) != 0) return
            dirtyBits.getAndUpdate { it or bit }
            return
        }
        getOrCreateSet(extraDirty).add(surfaceId)
    }

    fun hasDirty(): Boolean =
        dirtyBits.get() != 0 || (extraDirty.get()?.isNotEmpty() == true)

    fun consumeDirty(surfaceId: String): Boolean {
        val bit = surfaceBit(surfaceId)
        if (bit != 0) {
            if ((dirtyBits.get() and bit) == 0) return false
            val prev = dirtyBits.getAndUpdate { it and bit.inv() }
            return (prev and bit) != 0
        }
        val extra = extraDirty.get() ?: return false
        return extra.remove(surfaceId)
    }

    override fun trackEntity(entityId: Int) {
        synchronized(entityLock) {
            var arr = trackedEntities
            if (arr == null) {
                arr = IntArray(4)
                arr[0] = entityId
                trackedEntities = arr
                trackedCount = 1
                return
            }
            for (i in 0 until trackedCount) {
                if (arr[i] == entityId) return
            }
            if (trackedCount == arr.size) {
                arr = arr.copyOf(arr.size * 2)
                trackedEntities = arr
            }
            arr[trackedCount++] = entityId
        }
    }

    override fun untrackEntity(entityId: Int) {
        synchronized(entityLock) {
            val arr = trackedEntities ?: return
            for (i in 0 until trackedCount) {
                if (arr[i] == entityId) {
                    val last = --trackedCount
                    arr[i] = arr[last]
                    return
                }
            }
        }
    }

    fun drainTrackedEntities(): IntArray {
        synchronized(entityLock) {
            val arr = trackedEntities
            val count = trackedCount
            trackedEntities = null
            trackedCount = 0
            if (arr == null || count == 0) return EMPTY_INT_ARRAY
            return if (count == arr.size) arr else arr.copyOf(count)
        }
    }

    private companion object {
        val EMPTY_INT_ARRAY = IntArray(0)
        val BUILTIN_SURFACES = arrayOf("nametag", "belowname", "hologram", "sidebar", "tablist", "bossbar")

        fun surfaceBit(surfaceId: String): Int = when (surfaceId) {
            "nametag" -> 1 shl 0
            "belowname" -> 1 shl 1
            "hologram" -> 1 shl 2
            "sidebar" -> 1 shl 3
            "tablist" -> 1 shl 4
            "bossbar" -> 1 shl 5
            else -> 0
        }
    }
}

class ViewerRegistryImpl : ViewerRegistry {
    private val sessions = ConcurrentHashMap<UUID, ViewerSessionImpl>()
    private val version = AtomicLong(0L)

    private val snapshotLock = Any()

    @Volatile
    private var snapshot: List<ViewerSessionImpl>? = emptyList()

    fun add(session: ViewerSessionImpl) {
        synchronized(snapshotLock) {
            sessions[session.uuid] = session
            version.incrementAndGet()
            snapshot = null
        }
    }

    fun remove(uuid: UUID): ViewerSessionImpl? = synchronized(snapshotLock) {
        val removed = sessions.remove(uuid)
        if (removed != null) {
            version.incrementAndGet()
            snapshot = null
        }
        removed
    }

    override fun get(uuid: UUID): ViewerSessionImpl? = sessions[uuid]

    fun rosterVersion(): Long = version.get()

    override fun all(): Collection<ViewerSessionImpl> {
        snapshot?.let { return it }
        synchronized(snapshotLock) {
            snapshot?.let { return it }
            val rebuilt = sessions.values.toList()
            snapshot = rebuilt
            return rebuilt
        }
    }
}
