package cc.fraio.placard.surface.nametag

import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.viewer.ViewerSession
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class NametagRenderCache(
    private val targetLookup: (UUID) -> TargetPlayerState?,
) {
    private val slots = ConcurrentHashMap<UUID, TargetRenderSlot>()

    @Volatile
    private var generation: Long = 0L

    fun currentGeneration(): Long = generation

    fun invalidateTarget(uuid: UUID) {
        slots.remove(uuid)?.invalidated = true
    }

    fun clear() {
        generation++
        slots.clear()
    }

    fun resolveSlot(entry: TrackedTarget, targetUuid: UUID, currentGen: Long): TargetRenderSlot {
        val current = entry.targetSlot
        if (current != null && !current.invalidated && current.generation == currentGen) {
            return current
        }
        val slot = slots.computeIfAbsent(targetUuid) { TargetRenderSlot(currentGen, entry.entityId) }
        entry.targetSlot = slot
        return slot
    }

    fun resolveTarget(slot: TargetRenderSlot, targetUuid: UUID, tick: Long): TargetPlayerState? {
        if (tick <= 0L) return targetLookup(targetUuid)
        if (slot.snapshotTick == tick) return slot.snapshotState
        val fresh = targetLookup(targetUuid)
        slot.snapshotState = fresh
        slot.snapshotTick = tick
        return fresh
    }

    fun renderTeam(
        slot: TargetRenderSlot,
        config: NametagConfig,
        compiled: NametagConfig.CompiledTemplates,
        viewer: ViewerSession,
        targetUuid: UUID,
        tick: Long,
    ): TeamSnapshot {
        val supportsObjects = viewer.capabilities.supportsObjectComponents
        val prev = slot.team
        if (prev != null &&
            prev.tick == tick &&
            prev.supportsObjects == supportsObjects &&
            (prev.prefixRaw === config.prefix || prev.prefixRaw == config.prefix) &&
            (prev.suffixRaw === config.suffix || prev.suffixRaw == config.suffix)
        ) {
            return prev
        }
        val ctx = RenderContext(viewer, tick, targetUuid)
        val rawPrefix = compiled.prefix.render(ctx)
        val rawSuffix = compiled.suffix.render(ctx)
        if (prev != null &&
            prev.supportsObjects == supportsObjects &&
            (prev.prefixRaw === config.prefix || prev.prefixRaw == config.prefix) &&
            (prev.suffixRaw === config.suffix || prev.suffixRaw == config.suffix)
        ) {
            val samePrefix = prev.prefix === rawPrefix || prev.prefix == rawPrefix
            val sameSuffix = prev.suffix === rawSuffix || prev.suffix == rawSuffix
            if (samePrefix && sameSuffix) {
                prev.tick = tick
                return prev
            }
            val next = TeamSnapshot(
                tick = tick,
                prefixRaw = config.prefix,
                suffixRaw = config.suffix,
                supportsObjects = supportsObjects,
                prefix = if (samePrefix) prev.prefix else rawPrefix,
                suffix = if (sameSuffix) prev.suffix else rawSuffix,
            )
            slot.team = next
            return next
        }
        val next = TeamSnapshot(tick, config.prefix, config.suffix, supportsObjects, rawPrefix, rawSuffix)
        slot.team = next
        return next
    }

    fun renderLines(
        slot: TargetRenderSlot,
        config: NametagConfig,
        compiled: NametagConfig.CompiledTemplates,
        viewer: ViewerSession,
        targetUuid: UUID,
        tick: Long,
    ): Component {
        val templates = compiled.lines
        if (templates.isEmpty()) return Component.empty()
        val lines = config.lines
        val supportsObjects = viewer.capabilities.supportsObjectComponents
        val prev = slot.display
        if (prev != null &&
            prev.tick == tick &&
            prev.supportsObjects == supportsObjects &&
            (prev.lines === lines || prev.lines == lines)
        ) {
            return prev.component
        }
        val ctx = RenderContext(viewer, tick, targetUuid)
        val matchingPrev = if (prev != null &&
            prev.supportsObjects == supportsObjects &&
            (prev.lines === lines || prev.lines == lines)
        ) {
            prev
        } else {
            null
        }
        if (templates.size == 1) {
            val rendered = templates[0].render(ctx)
            if (matchingPrev != null && (matchingPrev.component === rendered || matchingPrev.component == rendered)) {
                matchingPrev.tick = tick
                return matchingPrev.component
            }
            slot.display = DisplaySnapshot(tick, lines, supportsObjects, rendered, emptyArray())
            return rendered
        }
        if (matchingPrev != null && matchingPrev.lineComponents.size == templates.size) {
            val prevParts = matchingPrev.lineComponents
            var firstChanged = -1
            var firstChangedComponent: Component? = null
            for (i in templates.indices) {
                val rendered = templates[i].render(ctx)
                if (rendered !== prevParts[i] && rendered != prevParts[i]) {
                    firstChanged = i
                    firstChangedComponent = rendered
                    break
                }
            }
            if (firstChanged == -1) {
                matchingPrev.tick = tick
                return matchingPrev.component
            }
            val parts = Array(templates.size) { i ->
                when {
                    i < firstChanged -> prevParts[i]
                    i == firstChanged -> firstChangedComponent ?: templates[i].render(ctx)
                    else -> templates[i].render(ctx)
                }
            }
            val joined = Component.join(JoinConfiguration.newlines(), parts.asList())
            if (matchingPrev.component == joined) {
                matchingPrev.tick = tick
                return matchingPrev.component
            }
            slot.display = DisplaySnapshot(tick, lines, supportsObjects, joined, parts)
            return joined
        }
        val parts = Array(templates.size) { i -> templates[i].render(ctx) }
        val joined = Component.join(JoinConfiguration.newlines(), parts.asList())
        slot.display = DisplaySnapshot(tick, lines, supportsObjects, joined, parts)
        return joined
    }

    internal class TargetRenderSlot(
        val generation: Long,
        entityId: Int = 0,
    ) {
        val hideTeamName: String = "plcd_h_${entityId.toUInt().toString(16)}"
        val displayTeamName: String = "plcd_t_${entityId.toUInt().toString(16)}"

        @Volatile
        var invalidated: Boolean = false

        @Volatile
        var snapshotTick: Long = -1L

        @Volatile
        var snapshotState: TargetPlayerState? = null

        @Volatile
        var display: DisplaySnapshot? = null

        @Volatile
        var team: TeamSnapshot? = null
    }

    internal class TeamSnapshot(
        @Volatile var tick: Long,
        val prefixRaw: String,
        val suffixRaw: String,
        val supportsObjects: Boolean,
        val prefix: Component,
        val suffix: Component,
    )

    internal class DisplaySnapshot(
        @Volatile var tick: Long,
        val lines: List<String>,
        val supportsObjects: Boolean,
        val component: Component,
        val lineComponents: Array<Component>,
    )
}
