package cc.fraio.placard.api

import cc.fraio.placard.api.action.ActionRegistry
import cc.fraio.placard.api.condition.ConditionRegistry
import cc.fraio.placard.api.hologram.HologramRegistry
import cc.fraio.placard.api.hologram.PopupSpec
import cc.fraio.placard.api.module.ModuleManager
import cc.fraio.placard.api.placeholder.PlaceholderRegistry
import cc.fraio.placard.api.profile.ProfileRegistry
import cc.fraio.placard.api.text.AnimationRegistry
import cc.fraio.placard.api.text.IconRegistry
import cc.fraio.placard.api.text.TemplateCompiler
import cc.fraio.placard.api.viewer.ViewerRegistry
import java.util.UUID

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
    val templates: TemplateCompiler

    fun currentTick(): Long
    fun reload(): ReloadResult

    /**
     * Forces a specific profile ID for [viewer], or passes `null` to restore automatic condition-based selection.
     * When [persist] is `false` (default), the override is session-only and will not overwrite the player's saved database setting.
     * Returns `false` if [viewer] is not online or [profileId] does not exist.
     */
    fun setProfileOverride(viewer: UUID, profileId: String?, persist: Boolean = false): Boolean

    /**
     * Enables or disables a surface (e.g. `"sidebar"`, `"tablist"`, `"bossbar"`) for [viewer] at runtime.
     * When [persist] is `false` (default), the change is session-only and will not overwrite the player's saved database setting.
     * Returns `false` if [viewer] is not online.
     */
    fun setSurfaceEnabled(viewer: UUID, surfaceId: String, enabled: Boolean, persist: Boolean = false): Boolean

    /**
     * Re-evaluates [viewer]'s active profile and marks all registered surfaces dirty.
     */
    fun refreshViewer(viewer: UUID)

    /**
     * Spawns a temporary, packet-based floating text popup that rises and fades out smoothly.
     */
    fun spawnPopup(spec: PopupSpec)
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
