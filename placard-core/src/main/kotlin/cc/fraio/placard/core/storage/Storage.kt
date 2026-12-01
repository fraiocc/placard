package cc.fraio.placard.core.storage

import cc.fraio.placard.api.hologram.HologramDefinition
import java.util.UUID
import java.util.concurrent.CompletableFuture

data class PlayerSettings(
    val uuid: UUID,
    val profileOverride: String? = null,
    val disabledSurfaces: Set<String> = emptySet(),
)

interface PlayerStorage {
    fun load(uuid: UUID): CompletableFuture<PlayerSettings>
    fun save(settings: PlayerSettings): CompletableFuture<Void>
    fun saveSync(settings: PlayerSettings) {
        save(settings).join()
    }
    fun close()
}

interface HologramStorage {
    fun loadAll(): CompletableFuture<List<HologramDefinition>>
    fun save(definition: HologramDefinition): CompletableFuture<Void>
    fun delete(id: String): CompletableFuture<Boolean>
}
