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
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

class BossbarSurface(
    private val engine: PlacardEngine,
) : Surface {
    override val id: String = "bossbar"

    private val states = ConcurrentHashMap<UUID, BossbarState>()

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
        states[viewer.uuid]?.let { state ->
            synchronized(state) {
                state.lastConfig = null
            }
        }
        viewer.markDirty(id)
    }

    override fun tick(viewer: ViewerSession) {
        val state = states.computeIfAbsent(viewer.uuid) { BossbarState() }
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

            if (state.lastConfig !== config) {
                state.lastConfig = config
                state.compiledBars = Array(config.bars.size) { compileBar(config.bars[it]) }
            }

            state.scratchVisibleIds.clear()
            val ctx = RenderContext(viewer, engine.currentTick())
            for (compiled in state.compiledBars) {
                val bar = compiled.bar
                if (!bar.condition.evaluate(viewer)) continue
                state.scratchVisibleIds.add(bar.id)

                val title = compiled.titleTemplate.render(ctx)
                val progress = compiled.staticProgress
                    ?: compiled.progressTemplate?.let { parseProgress(renderPlainTemplate(it, ctx)) }
                    ?: 1f
                val color = compiled.staticColor
                    ?: compiled.colorTemplate?.let { COLOR_MAP[renderPlainTemplate(it, ctx).uppercase()] }
                    ?: BossBarColor.PURPLE
                val overlay = compiled.staticOverlay
                    ?: compiled.overlayTemplate?.let { OVERLAY_MAP[renderPlainTemplate(it, ctx).uppercase()] }
                    ?: BossBarOverlay.PROGRESS
                val flags = bar.flags

                val existing = state.activeBars[bar.id]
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
                    state.activeBars[bar.id] = ActiveBarState(uuid, title, progress, color, overlay, flags)
                } else {
                    if (existing.lastTitle !== title && existing.lastTitle != title) {
                        existing.lastTitle = title
                        engine.packetBackend.bossbars.updateTitle(viewer.uuid, existing.uuid, title)
                    }
                    if (abs(existing.lastProgress - progress) > PROGRESS_EPSILON) {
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

            if (state.activeBars.size > state.scratchVisibleIds.size) {
                val iterator = state.activeBars.entries.iterator()
                while (iterator.hasNext()) {
                    val (barId, active) = iterator.next()
                    if (barId !in state.scratchVisibleIds) {
                        engine.packetBackend.bossbars.remove(viewer.uuid, active.uuid)
                        iterator.remove()
                    }
                }
            }
        }
    }

    private fun removeAll(viewer: UUID, state: BossbarState) {
        if (state.activeBars.isEmpty()) return
        for (active in state.activeBars.values) {
            engine.packetBackend.bossbars.remove(viewer, active.uuid)
        }
        state.activeBars.clear()
    }

    private fun compileBar(bar: BossbarDefinition): CompiledBar {
        val titleTemplate = engine.templates.compile(bar.text)
        val trimmedProgress = bar.progress.trim()
        val staticProgress = if (!isDynamicRaw(trimmedProgress)) parseProgress(trimmedProgress) else null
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

    private fun parseProgress(raw: String): Float {
        val parsed = raw.replace(',', '.').toFloatOrNull()
        if (parsed == null || !parsed.isFinite()) return 1f
        val normalized = if (parsed > 1f) parsed / 100f else parsed
        return normalized.coerceIn(0f, 1f)
    }

    private fun renderPlainTemplate(template: Template, ctx: RenderContext): String {
        val component = template.render(ctx)
        return buildString { appendPlainText(component, this) }.trim()
    }

    private fun appendPlainText(component: Component, out: StringBuilder) {
        if (component is TextComponent) {
            out.append(component.content())
        }
        for (child in component.children()) {
            appendPlainText(child, out)
        }
    }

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
        val activeBars: MutableMap<String, ActiveBarState> = LinkedHashMap()
        val scratchVisibleIds: MutableSet<String> = HashSet()
        var lastConfig: BossbarConfig? = null
        var compiledBars: Array<CompiledBar> = emptyArray()
    }

    private class ActiveBarState(
        val uuid: UUID,
        var lastTitle: Component,
        var lastProgress: Float,
        var lastColor: BossBarColor,
        var lastOverlay: BossBarOverlay,
        var lastFlags: Set<BossBarFlag>,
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
