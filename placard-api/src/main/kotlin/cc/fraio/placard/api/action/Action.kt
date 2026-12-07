package cc.fraio.placard.api.action

import cc.fraio.placard.api.viewer.ViewerSession

interface Action {
    val id: String
    fun execute(viewer: ViewerSession, context: ActionContext)
}

data class ActionContext(
    val surfaceId: String,
    val elementId: String,
    val arguments: String = "",
)

interface ActionRegistry {
    fun register(action: Action)
    fun unregister(id: String): Boolean
    fun get(id: String): Action?
    fun all(): Collection<Action>
}
