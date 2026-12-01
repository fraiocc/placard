package cc.fraio.placard.core.hologram

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.HologramRegistry
import cc.fraio.placard.api.hologram.HologramSource
import java.util.concurrent.ConcurrentHashMap

class HologramRegistryImpl : HologramRegistry {
    private val holograms = ConcurrentHashMap<String, HologramDefinition>()

    override fun get(id: String): HologramDefinition? = holograms[id]

    override fun all(): Collection<HologramDefinition> = holograms.values.toList()

    override fun register(definition: HologramDefinition) {
        holograms[definition.id] = definition
    }

    override fun unregister(id: String): Boolean = holograms.remove(id) != null

    fun clearConfigHolograms() {
        holograms.entries.removeIf { it.value.source == HologramSource.CONFIG }
    }

    fun replaceConfigHolograms(definitions: List<HologramDefinition>) {
        val nextIds = definitions.mapTo(HashSet(definitions.size)) { it.id }
        for (def in definitions) {
            holograms[def.id] = def
        }
        holograms.entries.removeIf { it.value.source == HologramSource.CONFIG && it.key !in nextIds }
    }
}
