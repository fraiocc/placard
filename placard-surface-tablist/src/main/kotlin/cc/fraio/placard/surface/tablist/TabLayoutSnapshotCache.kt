package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.text.SkinProfile
import net.kyori.adventure.text.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal class FilledSlot(
    val visualIndex: Int,
    val displayName: Component,
    val ping: Int,
    val skin: SkinProfile?,
)

internal class OverflowSlot(
    val visualIndex: Int,
    val template: Template,
    val remaining: Int,
)

internal class CachedGroupSnapshot(
    val tick: Long,
    val rosterVersion: Long,
    val allPlayers: List<ViewerSession>,
    val onlineIds: Set<UUID>,
    val filledSlots: Array<FilledSlot>,
    val overflowSlots: Array<OverflowSlot>,
)

internal class TabLayoutSnapshotCache(
    private val engine: PlacardEngine,
    private val surfaceId: String = "tablist",
) {
    private val groupSnapshots = ConcurrentHashMap<SnapshotKey, CachedGroupSnapshot>(4)
    private val rosterVersion = AtomicLong(1L)

    fun onRosterChange() {
        rosterVersion.incrementAndGet()
        groupSnapshots.clear()
    }

    fun clear() {
        groupSnapshots.clear()
        rosterVersion.incrementAndGet()
    }

    fun getSnapshot(
        viewer: ViewerSession,
        config: TablistConfig,
        layout: TabLayoutConfig,
        compiled: CompiledLayout,
        tick: Long,
    ): CachedGroupSnapshot {
        val ver = rosterVersion.get()
        val supportsObjects = viewer.capabilities.supportsObjectComponents
        val key = SnapshotKey(
            layout = IdentityLayoutKey(layout),
            sortMode = config.sortMode,
            sortPlaceholder = config.sortPlaceholder,
            playerFormat = config.playerFormat,
            supportsObjects = supportsObjects,
        )
        val existing = groupSnapshots[key]
        if (existing != null && existing.rosterVersion == ver) {
            if (compiled.groups.isEmpty() || existing.tick == tick) {
                return existing
            }
        }
        if (groupSnapshots.size >= MAX_SNAPSHOT_KEYS) {
            groupSnapshots.clear()
        }
        return checkNotNull(
            groupSnapshots.compute(key) { _, current ->
                if (current != null && current.rosterVersion == ver && (compiled.groups.isEmpty() || current.tick == tick)) {
                    return@compute current
                }
                buildSnapshot(viewer, config, layout, compiled, tick, ver)
            },
        )
    }

    private fun buildSnapshot(
        viewer: ViewerSession,
        config: TablistConfig,
        layout: TabLayoutConfig,
        compiled: CompiledLayout,
        tick: Long,
        rosterVer: Long,
    ): CachedGroupSnapshot {
        val allPlayers = TabPlayerSorter.sort(engine.viewers.all(), config, engine, preserveOrderWhenNone = false)
        val onlineIds = HashSet<UUID>((allPlayers.size * 4) / 3 + 1)
        for (i in allPlayers.indices) {
            onlineIds.add(allPlayers[i].uuid)
        }
        if (compiled.groups.isEmpty()) {
            return CachedGroupSnapshot(tick, rosterVer, allPlayers, onlineIds, emptyArray(), emptyArray())
        }

        val slotCount = layout.slotCount
        val assigned = HashSet<UUID>((allPlayers.size * 4) / 3 + 1)
        val filled = ArrayList<FilledSlot>(minOf(allPlayers.size, slotCount))
        val overflows = ArrayList<OverflowSlot>(2)
        val defaultPlayerTemplate = engine.templates.compile(config.playerFormat.ifBlank { "<ph:player_name>" })
        val onSkinResolved: () -> Unit = {
            for (online in engine.viewers.all()) {
                online.markDirty(surfaceId)
            }
        }

        for (group in compiled.groups) {
            val matching = ArrayList<ViewerSession>()
            for (i in allPlayers.indices) {
                val target = allPlayers[i]
                if (target.uuid in assigned) continue
                if (group.config.condition.evaluate(target)) {
                    matching.add(target)
                }
            }
            if (matching.isEmpty()) continue

            val visualSlots = group.visualSlots
            val overflowTemplate = group.overflowTemplate
            val hasOverflow = matching.size > visualSlots.size && overflowTemplate != null && visualSlots.isNotEmpty()
            val playerSlots = if (hasOverflow) visualSlots.size - 1 else minOf(matching.size, visualSlots.size)
            val formatTemplate = group.formatTemplate ?: defaultPlayerTemplate

            for (i in 0 until playerSlots) {
                val target = matching[i]
                assigned.add(target.uuid)
                val visual = visualSlots[i]
                if (visual !in 0 until slotCount) continue
                val targetCtx = RenderContext(viewer, tick, target.uuid)
                filled.add(
                    FilledSlot(
                        visualIndex = visual,
                        displayName = formatTemplate.render(targetCtx),
                        ping = resolvePing(target),
                        skin = resolveTargetSkin(target, onSkinResolved),
                    ),
                )
            }

            if (hasOverflow) {
                for (i in playerSlots until matching.size) {
                    assigned.add(matching[i].uuid)
                }
                val remaining = matching.size - playerSlots
                val visual = visualSlots[visualSlots.size - 1]
                if (visual in 0 until slotCount) {
                    overflows.add(OverflowSlot(visual, overflowTemplate, remaining))
                }
            }
        }

        return CachedGroupSnapshot(
            tick = tick,
            rosterVersion = rosterVer,
            allPlayers = allPlayers,
            onlineIds = onlineIds,
            filledSlots = filled.toTypedArray(),
            overflowSlots = if (overflows.isEmpty()) emptyArray() else overflows.toTypedArray(),
        )
    }

    private fun resolveTargetSkin(target: ViewerSession, onResolved: () -> Unit): SkinProfile? {
        val uuidKey = target.uuid.toString()
        engine.skinResolver.cached(uuidKey)?.let { return it }
        engine.skinResolver.cached(target.name)?.let { return it }
        return engine.skinResolver.resolveOrSchedule(uuidKey, onResolved)
    }

    private fun resolvePing(target: ViewerSession): Int {
        val raw = engine.placeholders.resolve(target, "ping")?.text?.trim() ?: return 0
        return raw.toIntOrNull() ?: 0
    }

    private class IdentityLayoutKey(val layout: TabLayoutConfig) {
        override fun equals(other: Any?): Boolean = other is IdentityLayoutKey && layout === other.layout
        override fun hashCode(): Int = System.identityHashCode(layout)
    }

    private data class SnapshotKey(
        val layout: IdentityLayoutKey,
        val sortMode: TabSortMode,
        val sortPlaceholder: String,
        val playerFormat: String,
        val supportsObjects: Boolean,
    )

    private companion object {
        const val MAX_SNAPSHOT_KEYS = 32
    }
}
