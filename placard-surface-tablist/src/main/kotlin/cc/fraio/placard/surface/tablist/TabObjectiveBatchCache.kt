package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.ScoreNumberFormat
import cc.fraio.placard.core.text.plainText
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

internal class TabObjectiveBatchCache(
    private val engine: PlacardEngine,
) {
    private val batchCache = ConcurrentHashMap<BatchKey, CachedTabObjectiveBatch>()
    private val buildingBatch = AtomicBoolean(false)
    private val generation = AtomicLong(0L)
    private val nextBatchId = AtomicLong(0L)

    @Volatile
    private var hotBatch: CachedTabObjectiveBatch? = null

    fun markStale() {
        generation.incrementAndGet()
        hotBatch?.tick = -1L
        for (batch in batchCache.values) {
            batch.tick = -1L
        }
    }

    fun invalidate() {
        generation.incrementAndGet()
        hotBatch = null
        batchCache.clear()
    }

    fun getBatch(
        viewer: ViewerSession,
        config: TabObjectiveConfig,
        compiledValue: Template,
        staticFormat: ScoreNumberFormat?,
        fixedFormatTemplate: Template?,
        supportsObjects: Boolean,
        supportsNumberFormat: Boolean,
        tick: Long,
    ): CachedTabObjectiveBatch {
        val hot = hotBatch
        if (hot != null && hot.matches(config, supportsObjects, supportsNumberFormat)) {
            if (hot.tick == tick) return hot
            scheduleAsyncRebuild(
                viewer, config, compiledValue, staticFormat, fixedFormatTemplate,
                supportsObjects, supportsNumberFormat, tick, hot,
            )
            return hotBatch?.takeIf { it.matches(config, supportsObjects, supportsNumberFormat) } ?: hot
        }

        val key = BatchKey(config.value, config.numberFormat, supportsObjects, supportsNumberFormat)
        val fast = batchCache[key]
        if (fast != null && fast.tick == tick) {
            hotBatch = fast
            return fast
        }
        if (fast != null) {
            scheduleAsyncRebuild(
                viewer, config, compiledValue, staticFormat, fixedFormatTemplate,
                supportsObjects, supportsNumberFormat, tick, fast,
            )
            return batchCache[key] ?: fast
        }

        if (batchCache.size >= 64) {
            batchCache.clear()
        }
        val created = checkNotNull(
            batchCache.compute(key) { _, existing ->
                if (existing != null && existing.tick == tick) {
                    return@compute existing
                }
                buildBatch(
                    viewer, config, compiledValue, staticFormat, fixedFormatTemplate,
                    supportsObjects, supportsNumberFormat, tick, existing,
                )
            },
        )
        hotBatch = created
        return created
    }

    private fun scheduleAsyncRebuild(
        viewer: ViewerSession,
        config: TabObjectiveConfig,
        compiledValue: Template,
        staticFormat: ScoreNumberFormat?,
        fixedFormatTemplate: Template?,
        supportsObjects: Boolean,
        supportsNumberFormat: Boolean,
        tick: Long,
        existing: CachedTabObjectiveBatch,
    ) {
        if (!buildingBatch.compareAndSet(false, true)) return
        val gen = generation.get()
        try {
            engine.scheduler.runAsync {
                try {
                    val rebuilt = buildBatch(
                        viewer, config, compiledValue, staticFormat, fixedFormatTemplate,
                        supportsObjects, supportsNumberFormat, tick, existing,
                    )
                    if (generation.get() == gen) {
                        val key = BatchKey(config.value, config.numberFormat, supportsObjects, supportsNumberFormat)
                        batchCache[key] = rebuilt
                        hotBatch = rebuilt
                    }
                } finally {
                    buildingBatch.set(false)
                }
            }
        } catch (t: Throwable) {
            buildingBatch.set(false)
            throw t
        }
    }

    private fun buildBatch(
        viewer: ViewerSession,
        config: TabObjectiveConfig,
        compiledValue: Template,
        staticFormat: ScoreNumberFormat?,
        fixedFormatTemplate: Template?,
        supportsObjects: Boolean,
        supportsNumberFormat: Boolean,
        tick: Long,
        existing: CachedTabObjectiveBatch?,
    ): CachedTabObjectiveBatch {
        val allViewers = engine.viewers.all()
        val entries: List<ViewerSession> = if (allViewers is List<*>) {
            @Suppress("UNCHECKED_CAST")
            allViewers as List<ViewerSession>
        } else {
            allViewers.toList()
        }
        val scores = IntArray(entries.size)
        val formats = arrayOfNulls<ScoreNumberFormat>(entries.size)
        val defaultFormat = if (!supportsNumberFormat) ScoreNumberFormat.Default else (staticFormat ?: ScoreNumberFormat.Default)

        for (i in entries.indices) {
            val target = entries[i]
            val targetCtx = RenderContext(viewer, tick, target.uuid)
            scores[i] = parseScore(compiledValue.render(targetCtx))
            formats[i] = if (supportsNumberFormat && fixedFormatTemplate != null) {
                val renderedComp = fixedFormatTemplate.render(targetCtx)
                val prevIdx = existing?.indexByUuid?.get(target.uuid)
                val prevFmt = if (prevIdx != null) existing.formats[prevIdx] as? ScoreNumberFormat.Fixed else null
                if (prevFmt != null && prevFmt.text === renderedComp) prevFmt else ScoreNumberFormat.Fixed(renderedComp)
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

        val indexByUuid = HashMap<UUID, Int>((entries.size * 4) / 3 + 1)
        for (i in entries.indices) {
            indexByUuid[entries[i].uuid] = i
        }
        val deltaScores: List<TabObjectiveDelta>?
        val removedFromPrev: List<String>?
        if (existing != null) {
            val changed = ArrayList<TabObjectiveDelta>()
            for (i in entries.indices) {
                val target = entries[i]
                val score = scores[i]
                val format = resolvedFormats[i]
                val prevIdx = existing.indexByUuid[target.uuid]
                val isChanged = prevIdx == null ||
                    existing.scores[prevIdx] != score ||
                    (existing.formats[prevIdx] !== format && existing.formats[prevIdx] != format)
                if (isChanged) {
                    changed.add(TabObjectiveDelta(target.name, score, format))
                }
            }
            val removed = ArrayList<String>()
            for (prevTarget in existing.entries) {
                if (prevTarget.uuid !in indexByUuid) {
                    removed.add(prevTarget.name)
                }
            }
            deltaScores = changed
            removedFromPrev = removed
        } else {
            deltaScores = null
            removedFromPrev = null
        }

        return CachedTabObjectiveBatch(
            id = nextBatchId.incrementAndGet(),
            prevBatchId = existing?.id ?: -1L,
            tick = tick,
            valueSpec = config.value,
            numberFormatSpec = config.numberFormat,
            supportsObjects = supportsObjects,
            supportsNumberFormat = supportsNumberFormat,
            entries = entries,
            scores = scores,
            formats = resolvedFormats,
            indexByUuid = indexByUuid,
            deltaScores = deltaScores,
            removedFromPrev = removedFromPrev,
        )
    }

    private fun sameBatchContent(
        existing: CachedTabObjectiveBatch,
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

    @Volatile
    private var lastScore: ParsedScore? = null

    private fun parseScore(component: Component): Int {
        val prev = lastScore
        if (prev != null && prev.component === component) return prev.score
        val plain = if (component is TextComponent && component.children().isEmpty()) {
            component.content()
        } else {
            component.plainText()
        }
        val trimmed = plain.trim()
        val result = trimmed.toIntOrNull() ?: run {
            val normalized = if (trimmed.indexOf(',') >= 0) trimmed.replace(',', '.') else trimmed
            val parsed = normalized.toDoubleOrNull()
            if (parsed == null || !parsed.isFinite()) 0 else parsed.roundToInt()
        }
        lastScore = ParsedScore(component, result)
        return result
    }

    private class ParsedScore(val component: Component, val score: Int)

    private data class BatchKey(
        val valueSpec: String,
        val numberFormatSpec: String,
        val supportsObjects: Boolean,
        val supportsNumberFormat: Boolean,
    )
}

internal class TabObjectiveDelta(
    val entry: String,
    val score: Int,
    val format: ScoreNumberFormat,
)

internal class CachedTabObjectiveBatch(
    val id: Long,
    val prevBatchId: Long,
    @Volatile var tick: Long,
    val valueSpec: String,
    val numberFormatSpec: String,
    val supportsObjects: Boolean,
    val supportsNumberFormat: Boolean,
    val entries: List<ViewerSession>,
    val scores: IntArray,
    val formats: Array<ScoreNumberFormat>,
    val indexByUuid: Map<UUID, Int>,
    val deltaScores: List<TabObjectiveDelta>? = null,
    val removedFromPrev: List<String>? = null,
) {
    fun matches(config: TabObjectiveConfig, supportsObjects: Boolean, supportsNumberFormat: Boolean): Boolean =
        this.supportsObjects == supportsObjects &&
            this.supportsNumberFormat == supportsNumberFormat &&
            (this.valueSpec === config.value || this.valueSpec == config.value) &&
            (this.numberFormatSpec === config.numberFormat || this.numberFormatSpec == config.numberFormat)
}
