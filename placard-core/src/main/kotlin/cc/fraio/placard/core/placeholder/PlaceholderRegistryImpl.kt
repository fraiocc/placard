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

    @Volatile
    var externalResolver: ((ViewerSession, String) -> PlaceholderValue?)? = null

    @Volatile
    var isSameRegion: ((ViewerSession) -> Boolean)? = null

    override fun register(provider: PlaceholderProvider) {
        providers[provider.id.lowercase()] = provider
    }

    override fun unregister(id: String) {
        providers.remove(id.lowercase())
    }

    override fun get(id: String): PlaceholderProvider? = providers[id.lowercase()]

    fun all(): Collection<PlaceholderProvider> = providers.values.toList()

    fun resolve(viewer: ViewerSession, rawKey: String): PlaceholderValue? {
        val colonIdx = rawKey.indexOf(':')
        val id = (if (colonIdx >= 0) rawKey.substring(0, colonIdx) else rawKey).lowercase()
        val args = if (colonIdx >= 0) rawKey.substring(colonIdx + 1) else ""

        val provider = providers[id] ?: return externalResolver?.invoke(viewer, rawKey)
        if (provider.affinity == ThreadAffinity.ANY) {
            return provider.resolve(viewer, args)
        }
        val cached = snapshots[viewer.uuid]?.get(rawKey.lowercase())
        if (cached != null) return cached
        if (isSameRegion?.invoke(viewer) == false) return null
        return provider.resolve(viewer, args)
    }

    fun refreshEntitySnapshots(viewer: ViewerSession) {
        val viewerSnapshots = snapshots.computeIfAbsent(viewer.uuid) { ConcurrentHashMap() }
        for (provider in providers.values) {
            if (provider.affinity == ThreadAffinity.ENTITY) {
                val resolved = provider.resolve(viewer, "")
                if (resolved != null) {
                    viewerSnapshots[provider.id.lowercase()] = resolved
                } else {
                    viewerSnapshots.remove(provider.id.lowercase())
                }
            }
        }
    }

    fun clearViewer(uuid: UUID) {
        snapshots.remove(uuid)
    }
}
