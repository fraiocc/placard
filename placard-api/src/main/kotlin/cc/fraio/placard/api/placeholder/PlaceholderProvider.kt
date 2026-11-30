package cc.fraio.placard.api.placeholder

import cc.fraio.placard.api.viewer.ViewerSession

/**
 * Declares which thread may safely sample a placeholder value on Folia.
 */
enum class ThreadAffinity {
    ANY,
    ENTITY,
    REGION,
    ASYNC,
}

data class PlaceholderValue(
    val text: String,
    val trustedMiniMessage: Boolean = false,
)

interface PlaceholderProvider {
    val id: String
    val affinity: ThreadAffinity
    fun resolve(viewer: ViewerSession, args: String): PlaceholderValue?
}

interface PlaceholderRegistry {
    fun register(provider: PlaceholderProvider)
    fun unregister(id: String)
    fun get(id: String): PlaceholderProvider?
}
