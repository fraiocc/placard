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

    override fun get(id: String): Profile? = profiles[id]

    override fun all(): Collection<Profile> = profiles.values.toList()

    override fun register(profile: Profile) {
        profiles[profile.id] = profile
    }

    override fun unregister(id: String) {
        profiles.remove(id)
    }

    fun clear() {
        profiles.clear()
    }

    fun replaceAll(next: List<Profile>) {
        val nextIds = next.mapTo(HashSet(next.size)) { it.id }
        next.forEach(::register)
        profiles.keys.removeIf { it !in nextIds }
    }

    fun selectFor(viewer: ViewerSession, overrideId: String? = null): Profile? {
        if (overrideId != null) {
            profiles[overrideId]?.let { return it }
        }
        return profiles.values
            .sortedByDescending { it.priority }
            .firstOrNull { it.condition.evaluate(viewer) }
    }
}
