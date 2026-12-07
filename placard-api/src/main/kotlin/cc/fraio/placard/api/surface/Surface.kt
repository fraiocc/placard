package cc.fraio.placard.api.surface

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.viewer.ViewerSession

/** [tick] is dispatched on the viewer's owning entity scheduler on Folia. */
interface Surface {
    val id: String
    fun onViewerJoin(viewer: ViewerSession)
    fun onViewerQuit(viewer: ViewerSession)
    fun onViewerRespawn(viewer: ViewerSession) {}
    fun onProfileChange(viewer: ViewerSession, profile: Profile?)
    fun tick(viewer: ViewerSession)
}

interface SurfaceConfig {
    val surfaceId: String
}
