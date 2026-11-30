package cc.fraio.placard.api.profile

import cc.fraio.placard.api.condition.Condition
import cc.fraio.placard.api.surface.SurfaceConfig

interface Profile {
    val id: String
    val priority: Int
    val condition: Condition
    fun surfaceConfig(surfaceId: String): SurfaceConfig?
}

interface ProfileRegistry {
    fun get(id: String): Profile?
    fun all(): Collection<Profile>
    fun register(profile: Profile)
    fun unregister(id: String)
}
