package cc.fraio.placard.core.profile

import cc.fraio.placard.api.condition.Condition
import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.profile.ProfileRegistry
import cc.fraio.placard.api.surface.SurfaceConfig
import cc.fraio.placard.api.viewer.ViewerSession
import java.util.concurrent.ConcurrentHashMap

data class SimpleProfile(
    override val id: String,
    override val priority: Int,
    override val condition: Condition,
    private val surfaces: Map<String, SurfaceConfig>,
) : Profile {
    override fun surfaceConfig(surfaceId: String): SurfaceConfig? = surfaces[surfaceId]
}

class ProfileRegistryImpl : ProfileRegistry {
    private val profiles = ConcurrentHashMap<String, Profile>()

    @Volatile
    private var sortedSnapshot: List<Profile> = emptyList()

    override fun get(id: String): Profile? = profiles[id]

    override fun all(): Collection<Profile> = sortedSnapshot

    override fun register(profile: Profile) {
        synchronized(this) {
            profiles[profile.id] = profile
            refreshSnapshot()
        }
    }

    override fun unregister(id: String) {
        synchronized(this) {
            if (profiles.remove(id) != null) {
                refreshSnapshot()
            }
        }
    }

    fun clear() {
        synchronized(this) {
            profiles.clear()
            sortedSnapshot = emptyList()
        }
    }

    fun replaceAll(next: List<Profile>) {
        synchronized(this) {
            val nextIds = next.mapTo(HashSet(next.size)) { it.id }
            next.forEach { profiles[it.id] = it }
            profiles.keys.removeIf { it !in nextIds }
            refreshSnapshot()
        }
    }

    fun selectFor(viewer: ViewerSession, overrideId: String? = null): Profile? {
        if (overrideId != null) {
            profiles[overrideId]?.let { return it }
        }
        return sortedSnapshot.firstOrNull { it.condition.evaluate(viewer) }
    }

    private fun refreshSnapshot() {
        sortedSnapshot = profiles.values.sortedWith(
            compareByDescending<Profile> { it.priority }.thenBy { it.id },
        )
    }
}
