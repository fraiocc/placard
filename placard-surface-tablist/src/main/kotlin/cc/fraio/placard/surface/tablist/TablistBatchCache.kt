package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.TabPlayerUpdate
import cc.fraio.placard.core.viewer.ViewerSessionImpl
import net.kyori.adventure.text.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal class TablistBatchCache(
    private val engine: PlacardEngine,
) {
    private val renderedNameCache = ConcurrentHashMap<UUID, CachedName>()
    private val sortedListCache = ConcurrentHashMap<SortCacheKey, CachedOrder>()
    private val renderedBatchCache = ConcurrentHashMap<RenderedBatchKey, CachedRenderedBatch>()
    private val buildingBatch = AtomicBoolean(false)
    private val generation = AtomicLong(0L)
    private val nextBatchId = AtomicLong(0L)

    @Volatile
    private var hotBatch: CachedRenderedBatch? = null

    fun markStale() {
        sortedListCache.clear()
        hotBatch?.tick = -1L
        for (batch in renderedBatchCache.values) {
            batch.tick = -1L
        }
    }

    fun invalidateBatches() {
        generation.incrementAndGet()
        hotBatch = null
        sortedListCache.clear()
        renderedBatchCache.clear()
    }

    fun onViewerQuit(uuid: UUID) {
        renderedNameCache.remove(uuid)
        markStale()
    }

    fun clearAll() {
        renderedNameCache.clear()
        invalidateBatches()
    }

    fun getRenderedBatch(
        viewer: ViewerSession,
        config: TablistConfig,
        supportsObjects: Boolean,
        tick: Long,
    ): CachedRenderedBatch {
        val hot = hotBatch
        if (hot != null && hot.matches(config, supportsObjects)) {
            if (hot.tick == tick) return hot
            scheduleAsyncRebuild(viewer, config, supportsObjects, tick, hot)
            return hotBatch?.takeIf { it.matches(config, supportsObjects) } ?: hot
        }

        val key = RenderedBatchKey(config.sortMode, config.sortPlaceholder, config.playerFormat, supportsObjects)
        val fast = renderedBatchCache[key]
        if (fast != null && fast.tick == tick) {
            hotBatch = fast
            return fast
        }
        if (fast != null) {
            scheduleAsyncRebuild(viewer, config, supportsObjects, tick, fast)
            return renderedBatchCache[key] ?: fast
        }
        if (renderedBatchCache.size >= 64) {
            renderedBatchCache.clear()
        }
        val created = checkNotNull(
            renderedBatchCache.compute(key) { _, existing ->
                if (existing != null && existing.tick == tick) {
                    return@compute existing
                }
                buildRenderedBatch(viewer, config, supportsObjects, tick, existing)
            },
        )
        hotBatch = created
        return created
    }

    private fun scheduleAsyncRebuild(
        viewer: ViewerSession,
        config: TablistConfig,
        supportsObjects: Boolean,
        tick: Long,
        existing: CachedRenderedBatch,
    ) {
        if (!buildingBatch.compareAndSet(false, true)) return
        val gen = generation.get()
        try {
            engine.scheduler.runAsync {
                try {
                    val rebuilt = buildRenderedBatch(viewer, config, supportsObjects, tick, existing)
                    if (generation.get() == gen) {
                        val key = RenderedBatchKey(config.sortMode, config.sortPlaceholder, config.playerFormat, supportsObjects)
                        renderedBatchCache[key] = rebuilt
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

    private fun buildRenderedBatch(
        viewer: ViewerSession,
        config: TablistConfig,
        supportsObjects: Boolean,
        tick: Long,
        existing: CachedRenderedBatch?,
    ): CachedRenderedBatch {
        val entries = getSortedEntries(config, tick)
        val names = if (config.hasPlayerFormat) {
            val compiledFormat = engine.templates.compile(config.playerFormat)
            val cacheCap = maxOf(MIN_NAME_CACHE_SIZE, entries.size * 2)
            ArrayList<Component>(entries.size).also { list ->
                for (target in entries) {
                    list.add(getRenderedPlayerName(viewer, target, config.playerFormat, compiledFormat, supportsObjects, tick, cacheCap))
                }
            }
        } else {
            emptyList()
        }
        return if (existing != null && existing.sortMode == config.sortMode && sameBatchContent(existing, entries, names)) {
            existing.tick = tick
            existing
        } else {
            val indexByUuid = HashMap<UUID, Int>((entries.size * 4) / 3 + 1)
            for (i in entries.indices) {
                indexByUuid[entries[i].uuid] = i
            }
            val prevId = existing?.id ?: -1L
            val deltaWithOrder = if (existing != null && config.sortMode != TabSortMode.NONE) {
                computeDelta(existing, entries, names, includeOrder = true)
            } else {
                null
            }
            val deltaNoOrder = if (existing != null && config.sortMode == TabSortMode.NONE) {
                computeDelta(existing, entries, names, includeOrder = false)
            } else {
                null
            }
            CachedRenderedBatch(
                id = nextBatchId.incrementAndGet(),
                prevBatchId = prevId,
                tick = tick,
                sortMode = config.sortMode,
                sortPlaceholder = config.sortPlaceholder,
                format = config.playerFormat,
                supportsObjects = supportsObjects,
                entries = entries,
                names = names,
                indexByUuid = indexByUuid,
                deltaWithOrder = deltaWithOrder,
                deltaNoOrder = deltaNoOrder,
            )
        }
    }

    private fun computeDelta(
        prev: CachedRenderedBatch,
        entries: List<ViewerSession>,
        names: List<Component>,
        includeOrder: Boolean,
    ): List<TabPlayerUpdate> {
        val total = entries.size
        val prevTotal = prev.entries.size
        val prevHadOrder = prev.sortMode != TabSortMode.NONE && includeOrder
        val hasFormat = names.isNotEmpty()
        val prevHasFormat = prev.names.isNotEmpty()
        val updates = ArrayList<TabPlayerUpdate>()
        for (i in entries.indices) {
            val target = entries[i]
            val displayName = if (hasFormat) names[i] else null
            val prevIdx = prev.indexByUuid[target.uuid]
            val prevName = if (prevHasFormat && prevIdx != null) prev.names[prevIdx] else null
            val nameChanged = hasFormat && (prevName == null || (prevName !== displayName && prevName != displayName))
            var orderChanged = false
            var newOrder = 0
            if (includeOrder) {
                newOrder = total - i
                val prevOrder = if (prevIdx != null && prevHadOrder) prevTotal - prevIdx else Int.MIN_VALUE
                if (prevOrder != newOrder) {
                    orderChanged = true
                }
            }
            if (nameChanged || orderChanged) {
                updates.add(
                    TabPlayerUpdate(
                        target = target.uuid,
                        displayName = if (nameChanged) displayName else null,
                        updateDisplayName = nameChanged,
                        listOrder = newOrder,
                        updateListOrder = orderChanged,
                    ),
                )
            }
        }
        return updates
    }

    private fun sameBatchContent(
        existing: CachedRenderedBatch,
        entries: List<ViewerSession>,
        names: List<Component>,
    ): Boolean {
        if (existing.entries.size != entries.size || existing.names.size != names.size) return false
        for (i in entries.indices) {
            if (existing.entries[i].uuid != entries[i].uuid) return false
            if (names.isNotEmpty() && existing.names[i] !== names[i] && existing.names[i] != names[i]) return false
        }
        return true
    }

    private fun getRenderedPlayerName(
        viewer: ViewerSession,
        target: ViewerSession,
        format: String,
        compiledFormat: Template,
        supportsObjects: Boolean,
        tick: Long,
        cacheCap: Int,
    ): Component {
        val cached = renderedNameCache[target.uuid]
        if (cached != null &&
            cached.tick == tick &&
            cached.supportsObjects == supportsObjects &&
            (cached.format === format || cached.format == format)
        ) {
            return cached.component
        }
        val rendered = compiledFormat.render(RenderContext(viewer, tick, target.uuid))
        val sameKey = cached != null && cached.supportsObjects == supportsObjects && (cached.format === format || cached.format == format)
        if (sameKey && (cached.component === rendered || cached.component == rendered)) {
            cached.tick = tick
            return cached.component
        }
        if (renderedNameCache.size >= cacheCap) {
            renderedNameCache.clear()
        }
        renderedNameCache[target.uuid] = CachedName(tick, format, supportsObjects, rendered)
        return rendered
    }

    private fun getSortedEntries(config: TablistConfig, tick: Long): List<ViewerSession> {
        val key = SortCacheKey(config.sortMode, config.sortPlaceholder)
        val cached = sortedListCache[key]
        if (cached != null && cached.tick == tick) {
            return cached.entries
        }
        val sorted = sortEntries(engine.viewers.all(), config)
        sortedListCache[key] = CachedOrder(tick, sorted)
        return sorted
    }

    private fun lowerNameOf(session: ViewerSession): String =
        (session as? ViewerSessionImpl)?.nameLower ?: session.name.lowercase()

    private fun sortEntries(all: Collection<ViewerSession>, config: TablistConfig): List<ViewerSession> =
        when (config.sortMode) {
            TabSortMode.NONE -> all.toList()
            TabSortMode.ALPHABETICAL -> {
                val sorted = ArrayList<ViewerSession>(all)
                sorted.sortWith(ALPHABETICAL_COMPARATOR)
                sorted
            }
            TabSortMode.PROFILE_PRIORITY -> {
                val indexed = ArrayList<Triple<ViewerSession, Int, String>>(all.size)
                for (session in all) {
                    indexed.add(Triple(session, session.activeProfile?.priority ?: 0, lowerNameOf(session)))
                }
                indexed.sortWith(compareByDescending<Triple<ViewerSession, Int, String>> { it.second }.thenBy { it.third })
                indexed.map { it.first }
            }
            TabSortMode.GROUP_WEIGHT -> sortByNumericPlaceholder(all, "group_weight")
            TabSortMode.PLACEHOLDER -> {
                val phKey = config.sortPlaceholder.trim().removePrefix("%").removeSuffix("%")
                sortByNumericPlaceholder(all, phKey)
            }
        }

    private fun sortByNumericPlaceholder(all: Collection<ViewerSession>, phKey: String): List<ViewerSession> {
        val scored = ArrayList<ScoredEntry>(all.size)
        for (session in all) {
            val score = engine.placeholders.resolve(session, phKey)?.text?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
            scored.add(ScoredEntry(session, score, lowerNameOf(session)))
        }
        scored.sortWith(
            compareByDescending<ScoredEntry> { it.score }
                .thenBy { it.lowerName },
        )
        val result = ArrayList<ViewerSession>(scored.size)
        for (entry in scored) result.add(entry.session)
        return result
    }

    private class CachedName(
        @Volatile var tick: Long,
        val format: String,
        val supportsObjects: Boolean,
        val component: Component,
    )

    private class ScoredEntry(
        val session: ViewerSession,
        val score: Double,
        val lowerName: String,
    )

    private data class SortCacheKey(
        val sortMode: TabSortMode,
        val sortPlaceholder: String,
    )

    private class CachedOrder(val tick: Long, val entries: List<ViewerSession>)

    private data class RenderedBatchKey(
        val sortMode: TabSortMode,
        val sortPlaceholder: String,
        val format: String,
        val supportsObjects: Boolean,
    )

    private companion object {
        const val MIN_NAME_CACHE_SIZE = 4096
        val ALPHABETICAL_COMPARATOR = Comparator<ViewerSession> { a, b ->
            val la = (a as? ViewerSessionImpl)?.nameLower ?: a.name.lowercase()
            val lb = (b as? ViewerSessionImpl)?.nameLower ?: b.name.lowercase()
            la.compareTo(lb)
        }
    }
}

internal class CachedRenderedBatch(
    val id: Long,
    val prevBatchId: Long,
    @Volatile var tick: Long,
    val sortMode: TabSortMode,
    val sortPlaceholder: String,
    val format: String,
    val supportsObjects: Boolean,
    val entries: List<ViewerSession>,
    val names: List<Component>,
    val indexByUuid: Map<UUID, Int>,
    private val deltaWithOrder: List<TabPlayerUpdate>? = null,
    private val deltaNoOrder: List<TabPlayerUpdate>? = null,
) {
    @Volatile
    private var cachedFullWithOrder: List<TabPlayerUpdate>? = null

    @Volatile
    private var cachedFullNoOrder: List<TabPlayerUpdate>? = null

    fun deltaUpdates(includeOrder: Boolean): List<TabPlayerUpdate>? =
        if (includeOrder) deltaWithOrder else deltaNoOrder

    fun matches(config: TablistConfig, supportsObjects: Boolean): Boolean =
        this.supportsObjects == supportsObjects &&
            this.sortMode == config.sortMode &&
            (this.format === config.playerFormat || this.format == config.playerFormat) &&
            (this.sortPlaceholder === config.sortPlaceholder || this.sortPlaceholder == config.sortPlaceholder)

    fun fullUpdates(includeOrder: Boolean): List<TabPlayerUpdate> {
        val existing = if (includeOrder) cachedFullWithOrder else cachedFullNoOrder
        if (existing != null) return existing
        val hasFormat = names.isNotEmpty()
        if (!hasFormat && !includeOrder) {
            val empty = emptyList<TabPlayerUpdate>()
            cachedFullNoOrder = empty
            return empty
        }
        val total = entries.size
        val built = ArrayList<TabPlayerUpdate>(total)
        for (i in entries.indices) {
            built.add(
                TabPlayerUpdate(
                    target = entries[i].uuid,
                    displayName = if (hasFormat) names[i] else null,
                    updateDisplayName = hasFormat,
                    listOrder = if (includeOrder) total - i else 0,
                    updateListOrder = includeOrder,
                ),
            )
        }
        if (includeOrder) cachedFullWithOrder = built else cachedFullNoOrder = built
        return built
    }
}
