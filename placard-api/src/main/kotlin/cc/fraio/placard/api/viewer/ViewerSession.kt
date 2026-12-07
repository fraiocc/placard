package cc.fraio.placard.api.viewer

import cc.fraio.placard.api.profile.Profile
import java.util.UUID

interface ViewerSession {
    val uuid: UUID
    val name: String
    val capabilities: ViewerCapabilities
    val activeProfile: Profile?
    val profileOverride: String?

    fun isSurfaceEnabled(surfaceId: String): Boolean
    fun markDirty(surfaceId: String)
    fun trackEntity(entityId: Int)
    fun untrackEntity(entityId: Int)
}

data class ViewerCapabilities(
    val protocolVersion: Int,
    val supportsObjectComponents: Boolean,
    val supportsDisplayEntities: Boolean,
    val supportsNumberFormat: Boolean,
    val supportsListOrder: Boolean,
    val supportsNameTagDistanceAttribute: Boolean,
)

interface ViewerRegistry {
    fun get(uuid: UUID): ViewerSession?
    fun all(): Collection<ViewerSession>
}
