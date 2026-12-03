package cc.fraio.placard.core.hologram

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.HologramRegistry
import cc.fraio.placard.api.hologram.HologramSource
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.floor

class HologramRegistryImpl : HologramRegistry {
    private val holograms = ConcurrentHashMap<String, HologramDefinition>()
    private val versionCounter = AtomicLong(0L)

    @Volatile
    private var snapshot: List<HologramDefinition> = emptyList()

    @Volatile
    private var byWorldSnapshot: Map<String, List<HologramDefinition>> = emptyMap()

    @Volatile
    private var worldGrids: Map<String, WorldHologramGrid> = emptyMap()

    fun version(): Long = versionCounter.get()

    override fun get(id: String): HologramDefinition? = holograms[id]

    override fun all(): Collection<HologramDefinition> = snapshot

    fun inWorld(world: String): List<HologramDefinition> =
        byWorldSnapshot[world.lowercase()] ?: emptyList()

    fun nearby(world: String, x: Double, z: Double): List<HologramDefinition> =
        worldGrids[world.lowercase()]?.query(x, z) ?: emptyList()

    override fun register(definition: HologramDefinition) {
        synchronized(this) {
            holograms[definition.id] = definition
            rebuildSnapshots()
        }
    }

    override fun unregister(id: String): Boolean {
        synchronized(this) {
            val removed = holograms.remove(id) != null
            if (removed) rebuildSnapshots()
            return removed
        }
    }

    fun replaceConfigHolograms(definitions: List<HologramDefinition>) {
        synchronized(this) {
            val nextIds = definitions.mapTo(HashSet(definitions.size)) { it.id }
            for (def in definitions) {
                holograms[def.id] = def
            }
            holograms.entries.removeIf { it.value.source == HologramSource.CONFIG && it.key !in nextIds }
            rebuildSnapshots()
        }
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
        val grids = HashMap<String, WorldHologramGrid>(grouped.size * 2)
        for ((world, list) in grouped) {
            grids[world] = WorldHologramGrid.build(list)
        }
        worldGrids = grids
        versionCounter.incrementAndGet()
    }

    private class WorldHologramGrid(
        private val flat: List<HologramDefinition>?,
        private val cells: Map<Long, List<HologramDefinition>>,
        private val globalFallback: List<HologramDefinition>,
    ) {
        fun query(x: Double, z: Double): List<HologramDefinition> {
            if (flat != null) return flat
            val bucket = cells[cellKey(x, z)]
            if (globalFallback.isEmpty()) return bucket ?: emptyList()
            if (bucket == null) return globalFallback
            val merged = ArrayList<HologramDefinition>(bucket.size + globalFallback.size)
            merged.addAll(bucket)
            merged.addAll(globalFallback)
            return merged
        }

        companion object {
            private const val FLAT_THRESHOLD = 16
            private const val MAX_GRID_RADIUS = 256.0
            private const val HYSTERESIS_PADDING = 8.0

            fun build(list: List<HologramDefinition>): WorldHologramGrid {
                if (list.size <= FLAT_THRESHOLD) {
                    return WorldHologramGrid(list, emptyMap(), emptyList())
                }
                val cells = HashMap<Long, MutableList<HologramDefinition>>()
                val fallback = mutableListOf<HologramDefinition>()
                for (def in list) {
                    val loc = def.location ?: continue
                    val radius = def.viewDistance + HYSTERESIS_PADDING
                    if (radius > MAX_GRID_RADIUS) {
                        fallback.add(def)
                        continue
                    }
                    val minCx = floor(loc.x - radius).toInt() shr CELL_SHIFT
                    val maxCx = floor(loc.x + radius).toInt() shr CELL_SHIFT
                    val minCz = floor(loc.z - radius).toInt() shr CELL_SHIFT
                    val maxCz = floor(loc.z + radius).toInt() shr CELL_SHIFT
                    for (cx in minCx..maxCx) {
                        for (cz in minCz..maxCz) {
                            cells.computeIfAbsent(packCell(cx, cz)) { mutableListOf() }.add(def)
                        }
                    }
                }
                return WorldHologramGrid(null, cells, fallback)
            }
        }
    }

    companion object {
        private const val CELL_SHIFT = 6

        fun cellKey(x: Double, z: Double): Long =
            packCell(floor(x).toInt() shr CELL_SHIFT, floor(z).toInt() shr CELL_SHIFT)

        private fun packCell(cx: Int, cz: Int): Long =
            (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)
    }
}
