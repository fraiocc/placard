package cc.fraio.placard.core.viewer

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.api.viewer.ViewerRegistry
import cc.fraio.placard.api.viewer.ViewerSession
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class ViewerSessionImpl(
    override val uuid: UUID,
    override val name: String,
    override val capabilities: ViewerCapabilities,
) : ViewerSession {
    val nameLower: String = name.lowercase()
    @Volatile
    override var activeProfile: Profile? = null

    @Volatile
    var profileOverride: String? = null

    private val disabledSurfaces = ConcurrentHashMap.newKeySet<String>()
    private val dirtySurfaces = ConcurrentHashMap.newKeySet<String>()
    private val virtualEntities = ConcurrentHashMap.newKeySet<Int>()

    override fun isSurfaceEnabled(surfaceId: String): Boolean = surfaceId !in disabledSurfaces

    fun setSurfaceEnabled(surfaceId: String, enabled: Boolean) {
        if (enabled) disabledSurfaces.remove(surfaceId) else disabledSurfaces.add(surfaceId)
    }

    fun disabledSurfacesSnapshot(): Set<String> = disabledSurfaces.toSet()

    override fun markDirty(surfaceId: String) {
        dirtySurfaces.add(surfaceId)
    }

    fun consumeDirty(surfaceId: String): Boolean = dirtySurfaces.remove(surfaceId)

    override fun trackEntity(entityId: Int) {
        virtualEntities.add(entityId)
    }

    override fun untrackEntity(entityId: Int) {
        virtualEntities.remove(entityId)
    }

    fun drainTrackedEntities(): IntArray {
        val ids = ArrayList<Int>(virtualEntities.size)
        val iterator = virtualEntities.iterator()
        while (iterator.hasNext()) {
            ids.add(iterator.next())
            iterator.remove()
        }
        return ids.toIntArray()
    }
}

class ViewerRegistryImpl : ViewerRegistry {
    private val sessions = ConcurrentHashMap<UUID, ViewerSessionImpl>()

    @Volatile
    private var snapshot: List<ViewerSessionImpl> = emptyList()

    fun add(session: ViewerSessionImpl) {
        sessions[session.uuid] = session
        snapshot = sessions.values.toList()
    }

    fun remove(uuid: UUID): ViewerSessionImpl? {
        val removed = sessions.remove(uuid)
        if (removed != null) snapshot = sessions.values.toList()
        return removed
    }

    override fun get(uuid: UUID): ViewerSessionImpl? = sessions[uuid]

    override fun all(): Collection<ViewerSessionImpl> = snapshot
}
