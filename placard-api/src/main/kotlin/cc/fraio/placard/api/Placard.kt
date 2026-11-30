package cc.fraio.placard.api

import cc.fraio.placard.api.action.ActionRegistry
import cc.fraio.placard.api.condition.ConditionRegistry
import cc.fraio.placard.api.hologram.HologramRegistry
import cc.fraio.placard.api.module.ModuleManager
import cc.fraio.placard.api.placeholder.PlaceholderRegistry
import cc.fraio.placard.api.profile.ProfileRegistry
import cc.fraio.placard.api.text.AnimationRegistry
import cc.fraio.placard.api.text.IconRegistry
import cc.fraio.placard.api.viewer.ViewerRegistry

interface Placard {
    val profiles: ProfileRegistry
    val holograms: HologramRegistry
    val icons: IconRegistry
    val animations: AnimationRegistry
    val placeholders: PlaceholderRegistry
    val conditions: ConditionRegistry
    val actions: ActionRegistry
    val modules: ModuleManager
    val viewers: ViewerRegistry

    fun reload(): ReloadResult
}

sealed interface ReloadResult {
    data class Success(val durationMillis: Long) : ReloadResult
    data class Failure(val errors: List<ConfigError>) : ReloadResult
}

data class ConfigError(
    val file: String,
    val path: String,
    val reason: String,
)
