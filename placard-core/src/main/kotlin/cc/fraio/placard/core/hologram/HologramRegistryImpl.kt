package cc.fraio.placard.core.hologram

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.HologramRegistry
import cc.fraio.placard.api.hologram.HologramSource
import java.util.concurrent.ConcurrentHashMap

class HologramRegistryImpl : HologramRegistry {
    private val holograms = ConcurrentHashMap<String, HologramDefinition>()

    @Volatile
    private var snapshot: List<HologramDefinition> = emptyList()

    override fun get(id: String): HologramDefinition? = holograms[id]

    override fun all(): Collection<HologramDefinition> = snapshot

    override fun register(definition: HologramDefinition) {
        holograms[definition.id] = definition
        snapshot = holograms.values.toList()
    }

    override fun unregister(id: String): Boolean {
        val removed = holograms.remove(id) != null
        if (removed) snapshot = holograms.values.toList()
        return removed
    }

    fun replaceConfigHolograms(definitions: List<HologramDefinition>) {
        val nextIds = definitions.mapTo(HashSet(definitions.size)) { it.id }
        for (def in definitions) {
            holograms[def.id] = def
        }
        holograms.entries.removeIf { it.value.source == HologramSource.CONFIG && it.key !in nextIds }
        snapshot = holograms.values.toList()
    }
}
