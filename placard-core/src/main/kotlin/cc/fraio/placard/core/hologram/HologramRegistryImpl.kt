package cc.fraio.placard.core.hologram

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.HologramRegistry
import cc.fraio.placard.api.hologram.HologramSource
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class HologramRegistryImpl : HologramRegistry {
    private val holograms = ConcurrentHashMap<String, HologramDefinition>()
    private val versionCounter = AtomicLong(0L)

    @Volatile
    private var snapshot: List<HologramDefinition> = emptyList()

    @Volatile
    private var byWorldSnapshot: Map<String, List<HologramDefinition>> = emptyMap()

    fun version(): Long = versionCounter.get()

    override fun get(id: String): HologramDefinition? = holograms[id]

    override fun all(): Collection<HologramDefinition> = snapshot

    fun inWorld(world: String): List<HologramDefinition> =
        byWorldSnapshot[world.lowercase()] ?: emptyList()

    override fun register(definition: HologramDefinition) {
        holograms[definition.id] = definition
        rebuildSnapshots()
    }

    override fun unregister(id: String): Boolean {
        val removed = holograms.remove(id) != null
        if (removed) rebuildSnapshots()
        return removed
    }

    fun replaceConfigHolograms(definitions: List<HologramDefinition>) {
        val nextIds = definitions.mapTo(HashSet(definitions.size)) { it.id }
        for (def in definitions) {
            holograms[def.id] = def
        }
        holograms.entries.removeIf { it.value.source == HologramSource.CONFIG && it.key !in nextIds }
        rebuildSnapshots()
    }

    private fun rebuildSnapshots() {
        val all = holograms.values.toList()
        snapshot = all
        val grouped = HashMap<String, MutableList<HologramDefinition>>()
        for (def in all) {
            val world = def.location?.world?.lowercase() ?: continue
            grouped.computeIfAbsent(world) { mutableListOf() }.add(def)
        }
        byWorldSnapshot = grouped
        versionCounter.incrementAndGet()
    }
}
