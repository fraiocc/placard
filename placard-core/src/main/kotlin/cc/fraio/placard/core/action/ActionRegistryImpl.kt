package cc.fraio.placard.core.action

import cc.fraio.placard.api.action.Action
import cc.fraio.placard.api.action.ActionRegistry
import java.util.concurrent.ConcurrentHashMap

class ActionRegistryImpl : ActionRegistry {
    private val actions = ConcurrentHashMap<String, Action>()

    override fun register(action: Action) {
        actions[action.id.lowercase()] = action
    }

    override fun unregister(id: String): Boolean = actions.remove(id.lowercase()) != null

    override fun get(id: String): Action? = actions[id.lowercase()]

    override fun all(): Collection<Action> = actions.values.toList()
}
