package cc.fraio.placard.surface.belowname

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.ObjectiveAction
import cc.fraio.placard.core.packet.ObjectiveSpec
import cc.fraio.placard.core.packet.PacketListener
import cc.fraio.placard.core.packet.ScoreNumberFormat
import cc.fraio.placard.core.packet.ScoreSpec
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

class BelownameSurface(
    private val engine: PlacardEngine,
) : Surface, PacketListener {
    override val id: String = "belowname"

    private val states = ConcurrentHashMap<UUID, BelownameState>()
    private val batchCache = ConcurrentHashMap<BatchKey, CachedBelownameBatch>()
    private val buildingBatch = AtomicBoolean(false)

    @Volatile
    private var hotBatch: CachedBelownameBatch? = null

    override fun onViewerJoin(viewer: ViewerSession) {
        states.computeIfAbsent(viewer.uuid) { BelownameState() }
        invalidateBatches()
    }

    override fun onViewerQuit(viewer: ViewerSession) {
        val state = states.remove(viewer.uuid)
        invalidateBatches()
        if (state != null) {
            synchronized(state) {
                removeIfCreated(viewer, state)
            }
        }
    }

    override fun onProfileChange(viewer: ViewerSession, profile: Profile?) {
        states[viewer.uuid]?.let { state ->
            synchronized(state) {
                state.needsDisplayResync = true
                state.lastConfig = null
            }
        }
        invalidateBatches()
        viewer.markDirty(id)
    }

    override fun onExternalBelowNameConflict(viewer: UUID, pluginHint: String?) {
        if (pluginHint == OBJECTIVE_NAME) return
        states[viewer]?.let { state ->
            synchronized(state) {
                if (state.created) {
                    state.needsDisplayResync = true
                }
            }
        }
    }

    fun clearCaches() {
        invalidateBatches()
    }

    private fun invalidateBatches() {
        hotBatch = null
        batchCache.clear()
    }

    override fun tick(viewer: ViewerSession) {
        val state = states.computeIfAbsent(viewer.uuid) { BelownameState() }
        synchronized(state) {
            if (!viewer.isSurfaceEnabled(id)) {
                removeIfCreated(viewer, state)
                return
            }

            val config = viewer.activeProfile?.surfaceConfig(id) as? BelownameConfig
            if (config == null || !config.condition.evaluate(viewer)) {
                removeIfCreated(viewer, state)
                return
            }

            if (state.lastConfig !== config) {
                state.lastConfig = config
                state.compiledText = engine.templates.compile(config.text)
                state.compiledNumber = engine.templates.compile(config.number)
                val trimmedFormat = config.numberFormat.trim()
                if (trimmedFormat.startsWith("fixed:", ignoreCase = true)) {
                    state.staticNumberFormat = null
                    state.fixedFormatTemplate = engine.templates.compile(trimmedFormat.substringAfter(':'))
                } else {
                    state.fixedFormatTemplate = null
                    state.staticNumberFormat = when {
                        trimmedFormat.equals("blank", ignoreCase = true) -> ScoreNumberFormat.Blank
                        else -> ScoreNumberFormat.Default
                    }
                }
            }

            val tick = engine.currentTick()
            val ctx = RenderContext(viewer, tick)
            val renderedTitle = state.compiledText!!.render(ctx)
            val supportsNumberFormat = viewer.capabilities.supportsNumberFormat
            val objectiveFormat = if (!supportsNumberFormat) {
                ScoreNumberFormat.Default
            } else {
                state.staticNumberFormat ?: ScoreNumberFormat.Default
            }

            if (!state.created) {
                engine.packetBackend.scoreboard.sendObjective(
                    viewer.uuid,
                    ObjectiveSpec(OBJECTIVE_NAME, ObjectiveAction.CREATE, renderedTitle, objectiveFormat),
                )
                engine.packetBackend.scoreboard.displayObjective(viewer.uuid, OBJECTIVE_NAME, BELOW_NAME_SLOT)
                state.created = true
                state.needsDisplayResync = false
                state.lastTitle = renderedTitle
                state.lastObjectiveFormat = objectiveFormat
            } else {
                val titleChanged = state.lastTitle !== renderedTitle && state.lastTitle != renderedTitle
                if (titleChanged || state.lastObjectiveFormat != objectiveFormat) {
                    state.lastTitle = renderedTitle
                    state.lastObjectiveFormat = objectiveFormat
                    engine.packetBackend.scoreboard.sendObjective(
                        viewer.uuid,
                        ObjectiveSpec(OBJECTIVE_NAME, ObjectiveAction.UPDATE, renderedTitle, objectiveFormat),
                    )
                }
                if (state.needsDisplayResync) {
                    state.needsDisplayResync = false
                    engine.packetBackend.scoreboard.displayObjective(viewer.uuid, OBJECTIVE_NAME, BELOW_NAME_SLOT)
                }
            }

            val batch = getBatch(
                viewer = viewer,
                config = config,
                compiledNumber = state.compiledNumber!!,
                staticFormat = state.staticNumberFormat,
                fixedFormatTemplate = state.fixedFormatTemplate,
                supportsObjects = viewer.capabilities.supportsObjectComponents,
                supportsNumberFormat = supportsNumberFormat,
                tick = tick,
            )
            val prevBatch = state.lastBatch
            if (prevBatch === batch) return

            for (i in batch.entries.indices) {
                val target = batch.entries[i]
                val score = batch.scores[i]
                val format = batch.formats[i]
                val prevIdx = prevBatch?.indexByUuid?.get(target.uuid)
                val changed = prevIdx == null ||
                    prevBatch.scores[prevIdx] != score ||
                    (prevBatch.formats[prevIdx] !== format && prevBatch.formats[prevIdx] != format)
                if (changed) {
                    engine.packetBackend.scoreboard.sendScore(
                        viewer.uuid,
                        ScoreSpec(
                            objective = OBJECTIVE_NAME,
                            entry = target.name,
                            score = score,
                            displayName = null,
                            numberFormat = format,
                        ),
                    )
                }
            }

            if (prevBatch != null) {
                for (prevTarget in prevBatch.entries) {
                    if (prevTarget.uuid !in batch.indexByUuid) {
                        engine.packetBackend.scoreboard.resetScore(viewer.uuid, OBJECTIVE_NAME, prevTarget.name)
                    }
                }
            }

            state.lastBatch = batch
        }
    }

    private fun getBatch(
        viewer: ViewerSession,
        config: BelownameConfig,
        compiledNumber: Template,
        staticFormat: ScoreNumberFormat?,
        fixedFormatTemplate: Template?,
        supportsObjects: Boolean,
        supportsNumberFormat: Boolean,
        tick: Long,
    ): CachedBelownameBatch {
        val hot = hotBatch
        if (hot != null && hot.matches(config, supportsObjects, supportsNumberFormat)) {
            if (hot.tick == tick) return hot
            if (!buildingBatch.compareAndSet(false, true)) return hot
            return try {
                val rebuilt = buildBatch(
                    viewer, config, compiledNumber, staticFormat, fixedFormatTemplate,
                    supportsObjects, supportsNumberFormat, tick, hot,
                )
                hotBatch = rebuilt
                batchCache[BatchKey(config.number, config.numberFormat, supportsObjects, supportsNumberFormat)] = rebuilt
                rebuilt
            } finally {
                buildingBatch.set(false)
            }
        }

        val key = BatchKey(config.number, config.numberFormat, supportsObjects, supportsNumberFormat)
        val fast = batchCache[key]
        if (fast != null && fast.tick == tick) {
            hotBatch = fast
            return fast
        }
        if (fast != null && !buildingBatch.compareAndSet(false, true)) {
            return fast
        }
        if (fast != null) {
            return try {
                val rebuilt = buildBatch(
                    viewer, config, compiledNumber, staticFormat, fixedFormatTemplate,
                    supportsObjects, supportsNumberFormat, tick, fast,
                )
                batchCache[key] = rebuilt
                hotBatch = rebuilt
                rebuilt
            } finally {
                buildingBatch.set(false)
            }
        }

        if (batchCache.size >= 64) {
            batchCache.clear()
        }
        val created = batchCache.compute(key) { _, existing ->
            if (existing != null && existing.tick == tick) {
                return@compute existing
            }
            buildBatch(
                viewer, config, compiledNumber, staticFormat, fixedFormatTemplate,
                supportsObjects, supportsNumberFormat, tick, existing,
            )
        }!!
        hotBatch = created
        return created
    }

    private fun buildBatch(
        viewer: ViewerSession,
        config: BelownameConfig,
        compiledNumber: Template,
        staticFormat: ScoreNumberFormat?,
        fixedFormatTemplate: Template?,
        supportsObjects: Boolean,
        supportsNumberFormat: Boolean,
        tick: Long,
        existing: CachedBelownameBatch?,
    ): CachedBelownameBatch {
        val entries = engine.viewers.all().toList()
        val scores = IntArray(entries.size)
        val formats = arrayOfNulls<ScoreNumberFormat>(entries.size)
        val defaultFormat = if (!supportsNumberFormat) ScoreNumberFormat.Default else (staticFormat ?: ScoreNumberFormat.Default)

        for (i in entries.indices) {
            val target = entries[i]
            val targetCtx = RenderContext(viewer, tick, target.uuid)
            scores[i] = parseScore(compiledNumber.render(targetCtx))
            formats[i] = if (supportsNumberFormat && fixedFormatTemplate != null) {
                ScoreNumberFormat.Fixed(fixedFormatTemplate.render(targetCtx))
            } else {
                defaultFormat
            }
        }

        @Suppress("UNCHECKED_CAST")
        val resolvedFormats = formats as Array<ScoreNumberFormat>
        if (existing != null && sameBatchContent(existing, entries, scores, resolvedFormats)) {
            existing.tick = tick
            return existing
        }

        val indexByUuid = HashMap<UUID, Int>(entries.size * 2)
        for (i in entries.indices) {
            indexByUuid[entries[i].uuid] = i
        }
        return CachedBelownameBatch(
            tick = tick,
            numberSpec = config.number,
            numberFormatSpec = config.numberFormat,
            supportsObjects = supportsObjects,
            supportsNumberFormat = supportsNumberFormat,
            entries = entries,
            scores = scores,
            formats = resolvedFormats,
            indexByUuid = indexByUuid,
        )
    }

    private fun sameBatchContent(
        existing: CachedBelownameBatch,
        entries: List<ViewerSession>,
        scores: IntArray,
        formats: Array<ScoreNumberFormat>,
    ): Boolean {
        if (existing.entries.size != entries.size) return false
        for (i in entries.indices) {
            if (existing.entries[i].uuid != entries[i].uuid) return false
            if (existing.scores[i] != scores[i]) return false
            if (existing.formats[i] !== formats[i] && existing.formats[i] != formats[i]) return false
        }
        return true
    }

    private fun parseScore(component: Component): Int {
        val plain = buildString { appendPlainText(component, this) }.trim()
        val parsed = plain.replace(',', '.').toDoubleOrNull()
        if (parsed == null || !parsed.isFinite()) return 0
        return parsed.roundToInt()
    }

    private fun appendPlainText(component: Component, out: StringBuilder) {
        if (component is TextComponent) {
            out.append(component.content())
        }
        for (child in component.children()) {
            appendPlainText(child, out)
        }
    }

    private fun removeIfCreated(viewer: ViewerSession, state: BelownameState) {
        if (!state.created) return
        state.created = false
        state.needsDisplayResync = false
        state.lastTitle = null
        state.lastObjectiveFormat = null
        state.lastBatch = null
        engine.packetBackend.scoreboard.sendObjective(
            viewer.uuid,
            ObjectiveSpec(OBJECTIVE_NAME, ObjectiveAction.REMOVE, Component.empty()),
        )
    }

    private data class BatchKey(
        val numberSpec: String,
        val numberFormatSpec: String,
        val supportsObjects: Boolean,
        val supportsNumberFormat: Boolean,
    )

    private class CachedBelownameBatch(
        @Volatile var tick: Long,
        val numberSpec: String,
        val numberFormatSpec: String,
        val supportsObjects: Boolean,
        val supportsNumberFormat: Boolean,
        val entries: List<ViewerSession>,
        val scores: IntArray,
        val formats: Array<ScoreNumberFormat>,
        val indexByUuid: Map<UUID, Int>,
    ) {
        fun matches(config: BelownameConfig, supportsObjects: Boolean, supportsNumberFormat: Boolean): Boolean =
            this.supportsObjects == supportsObjects &&
                this.supportsNumberFormat == supportsNumberFormat &&
                (this.numberSpec === config.number || this.numberSpec == config.number) &&
                (this.numberFormatSpec === config.numberFormat || this.numberFormatSpec == config.numberFormat)
    }

    private class BelownameState(
        var created: Boolean = false,
        var needsDisplayResync: Boolean = false,
        var lastTitle: Component? = null,
        var lastObjectiveFormat: ScoreNumberFormat? = null,
        var lastConfig: BelownameConfig? = null,
        var compiledText: Template? = null,
        var compiledNumber: Template? = null,
        var staticNumberFormat: ScoreNumberFormat? = null,
        var fixedFormatTemplate: Template? = null,
        var lastBatch: CachedBelownameBatch? = null,
    )

    private companion object {
        const val OBJECTIVE_NAME = "placard_bn"
        const val BELOW_NAME_SLOT = 2
    }
}
