package cc.fraio.placard.surface.nametag

import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.viewer.ViewerSession
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal class NametagRenderCache(
    private val targetLookup: (UUID) -> TargetPlayerState?,
) {
    private val slots = ConcurrentHashMap<UUID, TargetRenderSlot>()
    private val generation = AtomicLong(0L)

    fun currentGeneration(): Long = generation.get()

    fun invalidateTarget(uuid: UUID) {
        slots.remove(uuid)?.invalidated = true
    }

    fun clear() {
        generation.incrementAndGet()
        slots.clear()
    }

    fun resolveTarget(targetUuid: UUID): TargetPlayerState? = targetLookup(targetUuid)

    fun resolveSlot(entry: TrackedTarget, targetUuid: UUID, currentGen: Long): TargetRenderSlot {
        val current = entry.targetSlot
        if (current != null && !current.invalidated && current.generation == currentGen) {
            return current
        }
        val slot = slots.computeIfAbsent(targetUuid) { TargetRenderSlot(currentGen) }
        entry.targetSlot = slot
        return slot
    }

    fun renderTeam(
        slot: TargetRenderSlot?,
        config: NametagConfig,
        compiled: NametagConfig.CompiledTemplates,
        viewer: ViewerSession,
        targetUuid: UUID,
        tick: Long,
    ): TeamSnapshot {
        if (slot == null || tick <= 0L) {
            val ctx = RenderContext(viewer, tick, targetUuid)
            return TeamSnapshot(
                tick = tick,
                prefix = compiled.prefix.render(ctx),
                suffix = compiled.suffix.render(ctx),
                isStatic = compiled.teamStatic,
            )
        }

        val supportsObjects = viewer.capabilities.supportsObjectComponents
        val bucket = slot.teamBucket(config.prefix, config.suffix, supportsObjects)
        val prev = bucket.snapshot
        if (prev != null && (prev.isStatic || prev.tick == tick)) {
            return prev
        }
        if (!bucket.tryClaimTick(tick)) {
            if (prev != null) return prev
            val ctx = RenderContext(viewer, tick, targetUuid)
            val rendered = TeamSnapshot(
                tick = tick,
                prefix = compiled.prefix.render(ctx),
                suffix = compiled.suffix.render(ctx),
                isStatic = compiled.teamStatic,
            )
            if (bucket.snapshot == null) {
                bucket.snapshot = rendered
            }
            return rendered
        }

        val ctx = RenderContext(viewer, tick, targetUuid)
        val rawPrefix = if (prev != null && compiled.prefix.isStatic) prev.prefix else compiled.prefix.render(ctx)
        val rawSuffix = if (prev != null && compiled.suffix.isStatic) prev.suffix else compiled.suffix.render(ctx)

        if (prev != null) {
            val samePrefix = prev.prefix === rawPrefix || prev.prefix == rawPrefix
            val sameSuffix = prev.suffix === rawSuffix || prev.suffix == rawSuffix
            if (samePrefix && sameSuffix) {
                prev.tick = tick
                return prev
            }
            val next = TeamSnapshot(
                tick = tick,
                prefix = if (samePrefix) prev.prefix else rawPrefix,
                suffix = if (sameSuffix) prev.suffix else rawSuffix,
                isStatic = compiled.teamStatic,
            )
            bucket.snapshot = next
            return next
        }
        val next = TeamSnapshot(tick, rawPrefix, rawSuffix, compiled.teamStatic)
        bucket.snapshot = next
        return next
    }

    fun renderLines(
        slot: TargetRenderSlot?,
        config: NametagConfig,
        compiled: NametagConfig.CompiledTemplates,
        viewer: ViewerSession,
        targetUuid: UUID,
        tick: Long,
    ): Component {
        val templates = compiled.lines
        if (templates.isEmpty()) return Component.empty()

        if (slot == null || tick <= 0L) {
            return renderLinesUncached(templates, RenderContext(viewer, tick, targetUuid))
        }

        val supportsObjects = viewer.capabilities.supportsObjectComponents
        val bucket = slot.displayBucket(config.lines, supportsObjects)
        val prev = bucket.snapshot
        if (prev != null && (prev.isStatic || prev.tick == tick)) {
            return prev.component
        }
        if (!bucket.tryClaimTick(tick)) {
            if (prev != null) return prev.component
            val rendered = renderLinesUncached(templates, RenderContext(viewer, tick, targetUuid))
            if (bucket.snapshot == null && templates.size == 1) {
                bucket.snapshot = DisplaySnapshot(tick, rendered, emptyArray(), compiled.allLinesStatic)
            }
            return rendered
        }

        val ctx = RenderContext(viewer, tick, targetUuid)
        if (templates.size == 1) {
            val rendered = templates[0].render(ctx)
            if (prev != null && (prev.component === rendered || prev.component == rendered)) {
                prev.tick = tick
                return prev.component
            }
            bucket.snapshot = DisplaySnapshot(tick, rendered, emptyArray(), compiled.allLinesStatic)
            return rendered
        }

        if (prev != null && prev.lineComponents.size == templates.size) {
            val prevParts = prev.lineComponents
            var firstChanged = -1
            var firstChangedComponent: Component? = null
            for (i in templates.indices) {
                val tmpl = templates[i]
                if (tmpl.isStatic) continue
                val rendered = tmpl.render(ctx)
                if (rendered !== prevParts[i] && rendered != prevParts[i]) {
                    firstChanged = i
                    firstChangedComponent = rendered
                    break
                }
            }
            if (firstChanged == -1) {
                prev.tick = tick
                return prev.component
            }
            val parts = Array(templates.size) { i ->
                when {
                    i < firstChanged -> prevParts[i]
                    i == firstChanged -> firstChangedComponent!!
                    templates[i].isStatic -> prevParts[i]
                    else -> templates[i].render(ctx)
                }
            }
            val joined = Component.join(JoinConfiguration.newlines(), parts.asList())
            bucket.snapshot = DisplaySnapshot(tick, joined, parts, compiled.allLinesStatic)
            return joined
        }

        val parts = Array(templates.size) { i -> templates[i].render(ctx) }
        val joined = Component.join(JoinConfiguration.newlines(), parts.asList())
        bucket.snapshot = DisplaySnapshot(tick, joined, parts, compiled.allLinesStatic)
        return joined
    }

    private fun renderLinesUncached(
        templates: Array<cc.fraio.placard.api.text.Template>,
        ctx: RenderContext,
    ): Component {
        if (templates.size == 1) return templates[0].render(ctx)
        val parts = Array(templates.size) { i -> templates[i].render(ctx) }
        return Component.join(JoinConfiguration.newlines(), parts.asList())
    }

    internal class TargetRenderSlot(
        val generation: Long,
    ) {
        @Volatile
        var invalidated: Boolean = false

        @Volatile
        private var display0: DisplayBucket? = null

        @Volatile
        private var display1: DisplayBucket? = null

        @Volatile
        private var displayOverflow: ConcurrentHashMap<DisplayKey, DisplayBucket>? = null

        @Volatile
        private var team0: TeamBucket? = null

        @Volatile
        private var team1: TeamBucket? = null

        @Volatile
        private var teamOverflow: ConcurrentHashMap<TeamKey, TeamBucket>? = null

        fun displayBucket(lines: List<String>, supportsObjects: Boolean): DisplayBucket {
            val d0 = display0
            if (d0 != null && d0.matches(lines, supportsObjects)) return d0
            val d1 = display1
            if (d1 != null && d1.matches(lines, supportsObjects)) return d1
            return displayBucketSlow(lines, supportsObjects)
        }

        fun teamBucket(prefixRaw: String, suffixRaw: String, supportsObjects: Boolean): TeamBucket {
            val t0 = team0
            if (t0 != null && t0.matches(prefixRaw, suffixRaw, supportsObjects)) return t0
            val t1 = team1
            if (t1 != null && t1.matches(prefixRaw, suffixRaw, supportsObjects)) return t1
            return teamBucketSlow(prefixRaw, suffixRaw, supportsObjects)
        }

        private fun displayBucketSlow(lines: List<String>, supportsObjects: Boolean): DisplayBucket {
            synchronized(this) {
                val d0 = display0
                if (d0 != null && d0.matches(lines, supportsObjects)) return d0
                val d1 = display1
                if (d1 != null && d1.matches(lines, supportsObjects)) return d1
                if (d0 == null) {
                    val created = DisplayBucket(lines, supportsObjects)
                    display0 = created
                    return created
                }
                if (d1 == null) {
                    val created = DisplayBucket(lines, supportsObjects)
                    display1 = created
                    return created
                }
                var map = displayOverflow
                if (map == null) {
                    map = ConcurrentHashMap(4)
                    displayOverflow = map
                }
                return map.computeIfAbsent(DisplayKey(lines, supportsObjects)) {
                    DisplayBucket(lines, supportsObjects)
                }
            }
        }

        private fun teamBucketSlow(prefixRaw: String, suffixRaw: String, supportsObjects: Boolean): TeamBucket {
            synchronized(this) {
                val t0 = team0
                if (t0 != null && t0.matches(prefixRaw, suffixRaw, supportsObjects)) return t0
                val t1 = team1
                if (t1 != null && t1.matches(prefixRaw, suffixRaw, supportsObjects)) return t1
                if (t0 == null) {
                    val created = TeamBucket(prefixRaw, suffixRaw, supportsObjects)
                    team0 = created
                    return created
                }
                if (t1 == null) {
                    val created = TeamBucket(prefixRaw, suffixRaw, supportsObjects)
                    team1 = created
                    return created
                }
                var map = teamOverflow
                if (map == null) {
                    map = ConcurrentHashMap(4)
                    teamOverflow = map
                }
                return map.computeIfAbsent(TeamKey(prefixRaw, suffixRaw, supportsObjects)) {
                    TeamBucket(prefixRaw, suffixRaw, supportsObjects)
                }
            }
        }
    }

    internal data class DisplayKey(
        val lines: List<String>,
        val supportsObjects: Boolean,
    )

    internal data class TeamKey(
        val prefixRaw: String,
        val suffixRaw: String,
        val supportsObjects: Boolean,
    )

    internal class DisplayBucket(
        val lines: List<String>,
        val supportsObjects: Boolean,
    ) {
        @Volatile
        var snapshot: DisplaySnapshot? = null

        private val claimingTick = AtomicLong(-1L)

        fun matches(otherLines: List<String>, otherSupportsObjects: Boolean): Boolean =
            supportsObjects == otherSupportsObjects && (lines === otherLines || lines == otherLines)

        fun tryClaimTick(tick: Long): Boolean {
            val prev = claimingTick.get()
            if (prev >= tick) return false
            return claimingTick.compareAndSet(prev, tick)
        }
    }

    internal class TeamBucket(
        val prefixRaw: String,
        val suffixRaw: String,
        val supportsObjects: Boolean,
    ) {
        @Volatile
        var snapshot: TeamSnapshot? = null

        private val claimingTick = AtomicLong(-1L)

        fun matches(otherPrefix: String, otherSuffix: String, otherSupportsObjects: Boolean): Boolean =
            supportsObjects == otherSupportsObjects &&
                (prefixRaw === otherPrefix || prefixRaw == otherPrefix) &&
                (suffixRaw === otherSuffix || suffixRaw == otherSuffix)

        fun tryClaimTick(tick: Long): Boolean {
            val prev = claimingTick.get()
            if (prev >= tick) return false
            return claimingTick.compareAndSet(prev, tick)
        }
    }

    internal class TeamSnapshot(
        @Volatile var tick: Long,
        val prefix: Component,
        val suffix: Component,
        val isStatic: Boolean,
    )

    internal class DisplaySnapshot(
        @Volatile var tick: Long,
        val component: Component,
        val lineComponents: Array<Component>,
        val isStatic: Boolean,
    )
}
