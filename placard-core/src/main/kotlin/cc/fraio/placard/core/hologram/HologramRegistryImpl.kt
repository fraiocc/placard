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

    fun inWorld(world: String): List<HologramDefinition> {
        val map = byWorldSnapshot
        if (map.isEmpty()) return emptyList()
        return map[world] ?: map[world.lowercase()] ?: emptyList()
    }

    fun nearby(world: String, x: Double, z: Double): List<HologramDefinition> {
        val grids = worldGrids
        if (grids.isEmpty()) return emptyList()
        return (grids[world] ?: grids[world.lowercase()])?.query(x, z) ?: emptyList()
    }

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
        val all = holograms.values.sortedBy { it.id }
        snapshot = all
        val grouped = HashMap<String, MutableList<HologramDefinition>>()
        val canonicalNames = HashMap<String, String>()
        for (def in all) {
            val rawWorld = def.location?.world ?: continue
            val lower = rawWorld.lowercase()
            canonicalNames.putIfAbsent(lower, rawWorld)
            grouped.computeIfAbsent(lower) { mutableListOf() }.add(def)
        }
        val byWorld = HashMap<String, List<HologramDefinition>>(grouped.size * 4)
        val grids = HashMap<String, WorldHologramGrid>(grouped.size * 4)
        for ((lower, list) in grouped) {
            val grid = WorldHologramGrid.build(list)
            byWorld[lower] = list
            grids[lower] = grid
            val canonical = canonicalNames[lower]
            if (canonical != null && canonical != lower) {
                byWorld[canonical] = list
                grids[canonical] = grid
            }
        }
        byWorldSnapshot = byWorld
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
            return cells[cellKey(x, z)] ?: globalFallback
        }

        companion object {
            private const val FLAT_THRESHOLD = 16
            private const val MAX_GRID_RADIUS = 256.0
            private const val MAX_GRID_COORD = 30_000_000.0
            private const val HYSTERESIS_PADDING = 8.0
            private const val MAX_CELL_SPAN = 16

            fun build(list: List<HologramDefinition>): WorldHologramGrid {
                if (list.size <= FLAT_THRESHOLD) {
                    return WorldHologramGrid(list, emptyMap(), emptyList())
                }
                val cells = HashMap<Long, MutableList<HologramDefinition>>()
                val fallback = mutableListOf<HologramDefinition>()
                for (def in list) {
                    val loc = def.location ?: continue
                    if (!loc.x.isFinite() || !loc.z.isFinite() || !def.viewDistance.isFinite() || def.viewDistance <= 0.0) {
                        continue
                    }
                    val radius = def.viewDistance + HYSTERESIS_PADDING
                    if (radius > MAX_GRID_RADIUS ||
                        loc.x !in -MAX_GRID_COORD..MAX_GRID_COORD ||
                        loc.z !in -MAX_GRID_COORD..MAX_GRID_COORD
                    ) {
                        fallback.add(def)
                        continue
                    }
                    val minCx = floor(loc.x - radius).toInt() shr CELL_SHIFT
                    val maxCx = floor(loc.x + radius).toInt() shr CELL_SHIFT
                    val minCz = floor(loc.z - radius).toInt() shr CELL_SHIFT
                    val maxCz = floor(loc.z + radius).toInt() shr CELL_SHIFT
                    if (minCx > maxCx || minCz > maxCz || (maxCx - minCx) > MAX_CELL_SPAN || (maxCz - minCz) > MAX_CELL_SPAN) {
                        fallback.add(def)
                        continue
                    }
                    for (cx in minCx..maxCx) {
                        for (cz in minCz..maxCz) {
                            cells.computeIfAbsent(packCell(cx, cz)) { mutableListOf() }.add(def)
                        }
                    }
                }
                if (fallback.isNotEmpty()) {
                    for (bucket in cells.values) {
                        bucket.addAll(fallback)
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
