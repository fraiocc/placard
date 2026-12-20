package cc.fraio.placard.core.placeholder

import cc.fraio.placard.api.placeholder.PlaceholderProvider
import cc.fraio.placard.api.placeholder.PlaceholderRegistry
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity
import cc.fraio.placard.api.viewer.ViewerSession
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class PlaceholderRegistryImpl : PlaceholderRegistry {
    private val providers = ConcurrentHashMap<String, PlaceholderProvider>()
    private val snapshots = ConcurrentHashMap<UUID, ConcurrentHashMap<String, PlaceholderValue>>()
    private val activeEntityKeys = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var entityProviders: List<Pair<String, PlaceholderProvider>> = emptyList()

    @Volatile
    var externalResolver: ((ViewerSession, String) -> PlaceholderValue?)? = null

    @Volatile
    var isSameRegion: ((ViewerSession) -> Boolean)? = null

    override fun register(provider: PlaceholderProvider) {
        providers[provider.id.lowercase()] = provider
        rebuildEntityProviders()
    }

    override fun unregister(id: String) {
        providers.remove(id.lowercase())
        rebuildEntityProviders()
    }

    override fun get(id: String): PlaceholderProvider? = providers[id.lowercase()]

    fun isGlobalKey(rawKey: String): Boolean {
        val direct = providers[rawKey]
        if (direct != null) return !direct.perViewer
        val colonIdx = rawKey.indexOf(':')
        val id = (if (colonIdx >= 0) rawKey.substring(0, colonIdx) else rawKey).lowercase()
        val provider = providers[id] ?: return false
        return !provider.perViewer
    }

    override fun all(): Collection<PlaceholderProvider> = providers.values.toList()

    fun resolve(viewer: ViewerSession, rawKey: String): PlaceholderValue? {
        val direct = providers[rawKey]
        if (direct != null) {
            if (direct.affinity == ThreadAffinity.ANY) {
                return direct.resolve(viewer, "")
            }
            val cached = snapshots[viewer.uuid]?.get(rawKey)
            if (cached != null) return cached
            markEntityKeyActive(rawKey)
            if (isSameRegion?.invoke(viewer) == false) return null
            val resolved = direct.resolve(viewer, "")
            if (resolved != null) {
                snapshots.computeIfAbsent(viewer.uuid) { ConcurrentHashMap(4) }[rawKey] = resolved
            }
            return resolved
        }

        val colonIdx = rawKey.indexOf(':')
        val id = (if (colonIdx >= 0) rawKey.substring(0, colonIdx) else rawKey).lowercase()
        val args = if (colonIdx >= 0) rawKey.substring(colonIdx + 1) else ""

        val provider = providers[id] ?: return externalResolver?.invoke(viewer, rawKey)
        if (provider.affinity == ThreadAffinity.ANY) {
            return provider.resolve(viewer, args)
        }
        if (args.isEmpty()) {
            markEntityKeyActive(id)
        }
        val lowerKey = rawKey.lowercase()
        val cached = snapshots[viewer.uuid]?.get(lowerKey)
        if (cached != null) return cached
        if (isSameRegion?.invoke(viewer) == false) return null
        val resolved = provider.resolve(viewer, args)
        if (resolved != null && args.isEmpty()) {
            snapshots.computeIfAbsent(viewer.uuid) { ConcurrentHashMap(4) }[lowerKey] = resolved
        }
        return resolved
    }

    fun refreshEntitySnapshots(viewer: ViewerSession) {
        val entityList = entityProviders
        if (entityList.isEmpty()) return
        val viewerSnapshots = snapshots.computeIfAbsent(viewer.uuid) { ConcurrentHashMap(maxOf(4, entityList.size * 2)) }
        for ((key, provider) in entityList) {
            val resolved = provider.resolve(viewer, "")
            if (resolved != null) {
                if (viewerSnapshots[key] != resolved) {
                    viewerSnapshots[key] = resolved
                }
            } else {
                viewerSnapshots.remove(key)
            }
        }
    }

    fun clearViewer(uuid: UUID) {
        snapshots.remove(uuid)
    }

    fun clearActiveEntityKeys() {
        activeEntityKeys.clear()
        rebuildEntityProviders()
    }

    private fun markEntityKeyActive(key: String) {
        if (activeEntityKeys.add(key)) {
            rebuildEntityProviders()
        }
    }

    @Synchronized
    private fun rebuildEntityProviders() {
        entityProviders = providers.entries
            .filter { it.value.affinity == ThreadAffinity.ENTITY && it.key in activeEntityKeys }
            .map { it.key to it.value }
    }
}
