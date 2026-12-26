package cc.fraio.placard.surface.bossbar

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.BossBarColor
import cc.fraio.placard.core.packet.BossBarFlag
import cc.fraio.placard.core.packet.BossBarOverlay
import cc.fraio.placard.core.packet.BossBarSpec
import cc.fraio.placard.core.text.plainText
import net.kyori.adventure.text.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

class BossbarSurface(
    private val engine: PlacardEngine,
) : Surface {
    override val id: String = "bossbar"

    private val states = ConcurrentHashMap<UUID, BossbarState>()
    private val compiledConfigs = ConcurrentHashMap<BossbarConfig, Array<CompiledBar>>(4)

    override fun onViewerJoin(viewer: ViewerSession) {
        states.computeIfAbsent(viewer.uuid) { BossbarState() }
    }

    override fun onViewerQuit(viewer: ViewerSession) {
        val state = states.remove(viewer.uuid) ?: return
        synchronized(state) {
            removeAll(viewer.uuid, state)
        }
    }

    override fun onProfileChange(viewer: ViewerSession, profile: Profile?) {
        viewer.markDirty(id)
    }

    fun clearCaches() {
        compiledConfigs.clear()
        for (state in states.values) {
            synchronized(state) {
                state.lastConfig = null
                state.lastCompiled = null
            }
        }
    }

    fun cleanupAll() {
        for ((uuid, state) in states) {
            synchronized(state) {
                removeAll(uuid, state)
            }
        }
        states.clear()
        compiledConfigs.clear()
    }

    override fun tick(viewer: ViewerSession) {
        val state = states[viewer.uuid] ?: run {
            if (engine.viewers.get(viewer.uuid) !== viewer) return
            states.computeIfAbsent(viewer.uuid) { BossbarState() }
        }
        synchronized(state) {
            if (!viewer.isSurfaceEnabled(id)) {
                removeAll(viewer.uuid, state)
                return
            }

            val config = viewer.activeProfile?.surfaceConfig(id) as? BossbarConfig
            if (config == null || config.bars.isEmpty()) {
                removeAll(viewer.uuid, state)
                return
            }

            val compiledBars = state.lastCompiled?.takeIf { state.lastConfig === config }
                ?: compiledFor(config).also {
                    state.lastConfig = config
                    state.lastCompiled = it
                }
            var ctx: RenderContext? = null
            val tick = engine.currentTick()
            val visibleBars = state.visibleBuffer
            visibleBars.clear()
            val useMask = compiledBars.size <= 32
            var visibleMask = 0
            var visibleSet: HashSet<String>? = null
            var activeBars = state.activeBars

            for (i in compiledBars.indices) {
                val compiled = compiledBars[i]
                if (!compiled.bar.condition.evaluate(viewer)) continue
                visibleBars.add(compiled)
                if (useMask) {
                    visibleMask = visibleMask or (1 shl i)
                } else {
                    if (visibleSet == null) visibleSet = HashSet(compiledBars.size)
                    visibleSet.add(compiled.bar.id)
                }
            }

            if (activeBars != null && activeBars.isNotEmpty()) {
                var visIdx = 0
                var orderMismatch = false
                val iterator = activeBars.entries.iterator()
                while (iterator.hasNext()) {
                    val (barId, active) = iterator.next()
                    val stillVisible = if (useMask) {
                        var found = false
                        for (i in compiledBars.indices) {
                            if ((visibleMask and (1 shl i)) != 0 && compiledBars[i].bar.id == barId) {
                                found = true
                                break
                            }
                        }
                        found
                    } else {
                        visibleSet?.contains(barId) == true
                    }
                    if (!stillVisible) {
                        engine.packetBackend.bossbars.remove(viewer.uuid, active.uuid)
                        iterator.remove()
                    } else if (orderMismatch || visIdx >= visibleBars.size || barId != visibleBars[visIdx].bar.id) {
                        // Minecraft renders bossbars strictly in ADD arrival order; re-add trailing bars on mismatch.
                        orderMismatch = true
                        engine.packetBackend.bossbars.remove(viewer.uuid, active.uuid)
                        iterator.remove()
                    } else {
                        visIdx++
                    }
                }
            }

            for (compiled in visibleBars) {
                val bar = compiled.bar
                val existing = activeBars?.get(bar.id)
                if (existing != null &&
                    existing.lastCompiledBar === compiled &&
                    compiled.titleTemplate.isStatic &&
                    compiled.staticProgress != null &&
                    compiled.staticColor != null &&
                    compiled.staticOverlay != null &&
                    existing.lastFlags == bar.flags
                ) {
                    continue
                }
                val renderCtx = ctx ?: RenderContext(viewer, tick).also { ctx = it }
                val title = compiled.titleTemplate.render(renderCtx)

                var usesPercentScale = existing?.usesPercentScale ?: false
                val progressComp = compiled.progressTemplate?.render(renderCtx)
                val progress = compiled.staticProgress
                    ?: if (existing != null && progressComp != null &&
                        (existing.lastProgressComp === progressComp || existing.lastProgressComp == progressComp)
                    ) {
                        existing.lastProgress
                    } else if (progressComp != null) {
                        val rawProgress = progressComp.plainText().trim()
                        val parsed = parseProgress(rawProgress, usesPercentScale)
                        if (parsed.usesPercentScale) usesPercentScale = true
                        parsed.value
                    } else {
                        1f
                    }

                val colorComp = compiled.colorTemplate?.render(renderCtx)
                val color = compiled.staticColor
                    ?: if (existing != null && colorComp != null &&
                        (existing.lastColorComp === colorComp || existing.lastColorComp == colorComp)
                    ) {
                        existing.lastColor
                    } else if (colorComp != null) {
                        COLOR_MAP[colorComp.plainText().trim().uppercase()] ?: BossBarColor.PURPLE
                    } else {
                        BossBarColor.PURPLE
                    }

                val overlayComp = compiled.overlayTemplate?.render(renderCtx)
                val overlay = compiled.staticOverlay
                    ?: if (existing != null && overlayComp != null &&
                        (existing.lastOverlayComp === overlayComp || existing.lastOverlayComp == overlayComp)
                    ) {
                        existing.lastOverlay
                    } else if (overlayComp != null) {
                        OVERLAY_MAP[overlayComp.plainText().trim().uppercase()] ?: BossBarOverlay.PROGRESS
                    } else {
                        BossBarOverlay.PROGRESS
                    }

                val flags = bar.flags

                if (existing == null) {
                    val uuid = UUID.randomUUID()
                    engine.packetBackend.bossbars.add(
                        viewer.uuid,
                        BossBarSpec(
                            uuid = uuid,
                            title = title,
                            progress = progress,
                            color = color,
                            overlay = overlay,
                            flags = flags,
                        ),
                    )
                    if (activeBars == null) {
                        activeBars = LinkedHashMap(4)
                        state.activeBars = activeBars
                    }
                    activeBars[bar.id] = ActiveBarState(
                        uuid = uuid,
                        lastTitle = title,
                        lastProgress = progress,
                        lastColor = color,
                        lastOverlay = overlay,
                        lastFlags = flags,
                        usesPercentScale = usesPercentScale,
                        lastProgressComp = progressComp,
                        lastColorComp = colorComp,
                        lastOverlayComp = overlayComp,
                        lastCompiledBar = compiled,
                    )
                } else {
                    existing.lastCompiledBar = compiled
                    existing.lastProgressComp = progressComp
                    existing.lastColorComp = colorComp
                    existing.lastOverlayComp = overlayComp
                    existing.usesPercentScale = usesPercentScale
                    if (existing.lastTitle !== title && existing.lastTitle != title) {
                        existing.lastTitle = title
                        engine.packetBackend.bossbars.updateTitle(viewer.uuid, existing.uuid, title)
                    }
                    val progressChanged = abs(existing.lastProgress - progress) > PROGRESS_EPSILON ||
                        ((progress == 0f || progress == 1f) && existing.lastProgress != progress)
                    if (progressChanged) {
                        existing.lastProgress = progress
                        engine.packetBackend.bossbars.updateProgress(viewer.uuid, existing.uuid, progress)
                    }
                    if (existing.lastColor != color || existing.lastOverlay != overlay) {
                        existing.lastColor = color
                        existing.lastOverlay = overlay
                        engine.packetBackend.bossbars.updateStyle(viewer.uuid, existing.uuid, color, overlay)
                    }
                    if (existing.lastFlags != flags) {
                        existing.lastFlags = flags
                        engine.packetBackend.bossbars.updateFlags(viewer.uuid, existing.uuid, flags)
                    }
                }
            }
            visibleBars.clear()
        }
    }

    private fun compiledFor(config: BossbarConfig): Array<CompiledBar> {
        compiledConfigs[config]?.let { return it }
        if (compiledConfigs.size >= 64) compiledConfigs.clear()
        val created = Array(config.bars.size) { compileBar(config.bars[it]) }
        return compiledConfigs.putIfAbsent(config, created) ?: created
    }

    private fun removeAll(viewer: UUID, state: BossbarState) {
        val activeBars = state.activeBars ?: return
        if (activeBars.isEmpty()) return
        for (active in activeBars.values) {
            engine.packetBackend.bossbars.remove(viewer, active.uuid)
        }
        activeBars.clear()
    }

    private fun compileBar(bar: BossbarDefinition): CompiledBar {
        val titleTemplate = engine.templates.compile(bar.text)
        val trimmedProgress = bar.progress.trim()
        val staticProgress = if (!isDynamicRaw(trimmedProgress)) parseProgress(trimmedProgress, false).value else null
        val progressTemplate = if (staticProgress == null) engine.templates.compile(trimmedProgress) else null

        val trimmedColor = bar.color.trim()
        val staticColor = if (!isDynamicRaw(trimmedColor)) (COLOR_MAP[trimmedColor.uppercase()] ?: BossBarColor.PURPLE) else null
        val colorTemplate = if (staticColor == null) engine.templates.compile(trimmedColor) else null

        val trimmedOverlay = bar.overlay.trim()
        val staticOverlay = if (!isDynamicRaw(trimmedOverlay)) (OVERLAY_MAP[trimmedOverlay.uppercase()] ?: BossBarOverlay.PROGRESS) else null
        val overlayTemplate = if (staticOverlay == null) engine.templates.compile(trimmedOverlay) else null

        return CompiledBar(
            bar = bar,
            titleTemplate = titleTemplate,
            staticProgress = staticProgress,
            progressTemplate = progressTemplate,
            staticColor = staticColor,
            colorTemplate = colorTemplate,
            staticOverlay = staticOverlay,
            overlayTemplate = overlayTemplate,
        )
    }

    private fun isDynamicRaw(trimmed: String): Boolean =
        trimmed.contains('<') || trimmed.contains('%') || trimmed.contains('&') || trimmed.contains('§')

    private fun parseProgress(raw: String, percentScaleHint: Boolean): ParsedProgress {
        val trimmed = raw.trim()
        val hasPercentSuffix = trimmed.endsWith('%')
        val numericText = (if (hasPercentSuffix) trimmed.dropLast(1).trim() else trimmed).replace(',', '.')
        val parsed = numericText.toFloatOrNull()
        if (parsed == null || !parsed.isFinite()) return ParsedProgress(1f, percentScaleHint)
        val usePercentScale = hasPercentScale(hasPercentSuffix, parsed, numericText, percentScaleHint)
        val normalized = if (usePercentScale) parsed / 100f else parsed
        val nextHint = percentScaleHint || hasPercentSuffix || parsed > 1f
        return ParsedProgress(normalized.coerceIn(0f, 1f), nextHint)
    }

    private fun hasPercentScale(
        hasPercentSuffix: Boolean,
        parsed: Float,
        numericText: String,
        percentScaleHint: Boolean,
    ): Boolean = when {
        hasPercentSuffix -> true
        parsed > 1f -> true
        percentScaleHint && !numericText.contains('.') -> true
        else -> false
    }

    private class ParsedProgress(val value: Float, val usesPercentScale: Boolean)

    private class CompiledBar(
        val bar: BossbarDefinition,
        val titleTemplate: Template,
        val staticProgress: Float?,
        val progressTemplate: Template?,
        val staticColor: BossBarColor?,
        val colorTemplate: Template?,
        val staticOverlay: BossBarOverlay?,
        val overlayTemplate: Template?,
    )

    private class BossbarState {
        var lastConfig: BossbarConfig? = null
        var lastCompiled: Array<CompiledBar>? = null
        var activeBars: LinkedHashMap<String, ActiveBarState>? = null
        val visibleBuffer: ArrayList<CompiledBar> = ArrayList(4)
    }

    private class ActiveBarState(
        val uuid: UUID,
        var lastTitle: Component,
        var lastProgress: Float,
        var lastColor: BossBarColor,
        var lastOverlay: BossBarOverlay,
        var lastFlags: Set<BossBarFlag>,
        var usesPercentScale: Boolean = false,
        var lastProgressComp: Component? = null,
        var lastColorComp: Component? = null,
        var lastOverlayComp: Component? = null,
        var lastCompiledBar: CompiledBar? = null,
    )

    private companion object {
        const val PROGRESS_EPSILON = 0.0005f

        val COLOR_MAP = BossBarColor.entries.associateBy { it.name }
        val OVERLAY_MAP = mapOf(
            "PROGRESS" to BossBarOverlay.PROGRESS,
            "SOLID" to BossBarOverlay.PROGRESS,
            "NOTCHED_6" to BossBarOverlay.NOTCHED_6,
            "SEGMENTED_6" to BossBarOverlay.NOTCHED_6,
            "NOTCHED_10" to BossBarOverlay.NOTCHED_10,
            "SEGMENTED_10" to BossBarOverlay.NOTCHED_10,
            "NOTCHED_12" to BossBarOverlay.NOTCHED_12,
            "SEGMENTED_12" to BossBarOverlay.NOTCHED_12,
            "NOTCHED_20" to BossBarOverlay.NOTCHED_20,
            "SEGMENTED_20" to BossBarOverlay.NOTCHED_20,
        )
    }
}
