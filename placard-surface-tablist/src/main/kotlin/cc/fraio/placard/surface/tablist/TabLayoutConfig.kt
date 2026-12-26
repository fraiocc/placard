package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.condition.Condition
import cc.fraio.placard.core.condition.ConditionRegistryImpl
import org.spongepowered.configurate.ConfigurationNode

enum class TabLayoutDirection {
    COLUMNS,
    ROWS,
}

data class FixedSlotConfig(
    val slot: Int,
    val text: String,
    val skin: String? = null,
    val ping: Int? = null,
)

data class LayoutGroupConfig(
    val id: String,
    val condition: Condition = Condition { true },
    val slots: IntArray,
    val format: String? = null,
    val overflowText: String? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LayoutGroupConfig) return false
        return id == other.id &&
            condition == other.condition &&
            slots.contentEquals(other.slots) &&
            format == other.format &&
            overflowText == other.overflowText
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + condition.hashCode()
        result = 31 * result + slots.contentHashCode()
        result = 31 * result + (format?.hashCode() ?: 0)
        result = 31 * result + (overflowText?.hashCode() ?: 0)
        return result
    }
}

data class TabLayoutConfig(
    val id: String,
    val priority: Int = 0,
    val condition: Condition = Condition { true },
    val direction: TabLayoutDirection = TabLayoutDirection.COLUMNS,
    val slotCount: Int = 80,
    val defaultSkin: String? = null,
    val emptySlotPing: Int = 1000,
    val fixedSlots: Map<Int, FixedSlotConfig> = emptyMap(),
    val groups: List<LayoutGroupConfig> = emptyList(),
) {
    init {
        require(slotCount in 1..80) { "slotCount must be in 1..80, got $slotCount" }
    }

    @Volatile
    internal var compiledCache: CompiledLayout? = null

    fun visualIndex(logicalSlot: Int): Int {
        if (direction == TabLayoutDirection.COLUMNS || slotCount <= 20 || logicalSlot !in 0 until slotCount) {
            return logicalSlot
        }
        val cols = ((slotCount + 19) / 20).coerceAtLeast(1)
        val rows = (slotCount + cols - 1) / cols
        val lastColRows = slotCount - (cols - 1) * rows
        val fullRowSlots = lastColRows * cols
        return if (logicalSlot < fullRowSlots) {
            val row = logicalSlot / cols
            val col = logicalSlot % cols
            col * rows + row
        } else {
            val rem = logicalSlot - fullRowSlots
            val shortCols = (cols - 1).coerceAtLeast(1)
            val row = lastColRows + rem / shortCols
            val col = rem % shortCols
            col * rows + row
        }
    }

    companion object {
        fun parseAll(node: ConfigurationNode, conditions: ConditionRegistryImpl? = null): List<TabLayoutConfig> {
            if (node.virtual() || !node.isMap) return emptyList()
            val result = mutableListOf<TabLayoutConfig>()
            for ((key, child) in node.childrenMap()) {
                val parsed = parseOne(key.toString(), child, conditions)
                if (parsed != null) result += parsed
            }
            return result.sortedWith(compareByDescending<TabLayoutConfig> { it.priority }.thenBy { it.id })
        }

        fun parseOne(
            id: String,
            node: ConfigurationNode,
            conditions: ConditionRegistryImpl? = null,
        ): TabLayoutConfig? {
            if (node.virtual() || !node.node("enabled").getBoolean(true)) return null
            val priority = node.node("priority").getInt(0)
            val condExpr = node.node("condition").string
                ?: node.node("view-condition").string
                ?: "true"
            val condition = conditions?.parse(condExpr) ?: Condition { true }
            val dirStr = node.node("direction").getString("COLUMNS") ?: "COLUMNS"
            val direction = TabLayoutDirection.entries.firstOrNull {
                it.name.equals(dirStr.trim(), ignoreCase = true)
            } ?: TabLayoutDirection.COLUMNS
            val slotCount = node.node("slots").getInt(80).coerceIn(1, 80)
            val defaultSkin = node.node("default-skin").string?.trim()?.takeIf { it.isNotEmpty() }
            val emptySlotPing = if (!node.node("empty-slot-ping").virtual()) {
                node.node("empty-slot-ping").getInt(1000)
            } else {
                node.node("empty-slot-ping-value").getInt(1000)
            }
            val defaultOverflowText = node.node("remaining-players-text").string
                ?.takeIf { it.isNotEmpty() }
                ?.replace("%s", "<ph:remaining>")

            val fixedSlots = parseFixedSlots(node.node("fixed-slots"), slotCount)
            val groups = parseGroups(node.node("groups"), slotCount, conditions, defaultOverflowText)

            return TabLayoutConfig(
                id = id,
                priority = priority,
                condition = condition,
                direction = direction,
                slotCount = slotCount,
                defaultSkin = defaultSkin,
                emptySlotPing = emptySlotPing,
                fixedSlots = fixedSlots,
                groups = groups,
            )
        }

        private fun parseFixedSlots(node: ConfigurationNode, slotCount: Int): Map<Int, FixedSlotConfig> {
            if (node.virtual()) return emptyMap()
            val out = LinkedHashMap<Int, FixedSlotConfig>()
            if (node.isMap) {
                for ((key, child) in node.childrenMap()) {
                    val slotNum = key.toString().trim().toIntOrNull() ?: continue
                    if (slotNum !in 1..slotCount) continue
                    val idx = slotNum - 1
                    val spec = if (child.isMap) {
                        FixedSlotConfig(
                            slot = idx,
                            text = child.node("text").string ?: "",
                            skin = child.node("skin").string?.trim()?.takeIf { it.isNotEmpty() },
                            ping = if (child.node("ping").virtual()) null else child.node("ping").getInt(0),
                        )
                    } else {
                        FixedSlotConfig(slot = idx, text = child.string ?: "")
                    }
                    out[idx] = spec
                }
            } else if (node.isList) {
                val lines = node.getList(String::class.java, emptyList()) ?: emptyList()
                for (raw in lines) {
                    val parts = raw.split('|')
                    val slotNum = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: continue
                    if (slotNum !in 1..slotCount) continue
                    val idx = slotNum - 1
                    val text = parts.getOrNull(1) ?: ""
                    val skin = parts.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() }
                    val ping = parts.getOrNull(3)?.trim()?.toIntOrNull()
                    out[idx] = FixedSlotConfig(slot = idx, text = text, skin = skin, ping = ping)
                }
            }
            return out
        }

        private fun parseGroups(
            node: ConfigurationNode,
            slotCount: Int,
            conditions: ConditionRegistryImpl?,
            defaultOverflowText: String? = null,
        ): List<LayoutGroupConfig> {
            if (node.virtual() || !node.isMap) return emptyList()
            val out = mutableListOf<LayoutGroupConfig>()
            for ((key, child) in node.childrenMap()) {
                val condExpr = child.node("condition").getString("true") ?: "true"
                val condition = conditions?.parse(condExpr) ?: Condition { true }
                val slots = parseSlotRanges(child.node("slots"), slotCount)
                if (slots.isEmpty()) continue
                val format = child.node("format").string?.takeIf { it.isNotEmpty() }
                val overflowText = child.node("overflow-text").string?.takeIf { it.isNotEmpty() } ?: defaultOverflowText
                out += LayoutGroupConfig(
                    id = key.toString(),
                    condition = condition,
                    slots = slots,
                    format = format,
                    overflowText = overflowText,
                )
            }
            return out
        }

        internal fun parseSlotRanges(node: ConfigurationNode, slotCount: Int): IntArray {
            if (node.virtual()) return IntArray(0)
            val rawItems = if (node.isList) {
                node.childrenList().mapNotNull { it.string }
            } else {
                listOfNotNull(node.string)
            }
            val indices = LinkedHashSet<Int>()
            for (item in rawItems) {
                for (token in item.split(',')) {
                    val trimmed = token.trim()
                    if (trimmed.isEmpty()) continue
                    if ('-' in trimmed) {
                        val bounds = trimmed.split('-', limit = 2)
                        val start = bounds[0].trim().toIntOrNull() ?: continue
                        val end = bounds[1].trim().toIntOrNull() ?: continue
                        val lo = minOf(start, end).coerceAtLeast(1)
                        val hi = maxOf(start, end).coerceAtMost(slotCount)
                        for (s in lo..hi) {
                            indices += (s - 1)
                        }
                    } else {
                        val single = trimmed.toIntOrNull() ?: continue
                        if (single in 1..slotCount) {
                            indices += (single - 1)
                        }
                    }
                }
            }
            return indices.toIntArray()
        }
    }
}
