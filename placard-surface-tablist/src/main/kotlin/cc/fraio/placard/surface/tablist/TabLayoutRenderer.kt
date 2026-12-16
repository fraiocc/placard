package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.TabFakeEntry
import cc.fraio.placard.core.packet.TabPlayerUpdate
import cc.fraio.placard.core.text.SkinProfile
import cc.fraio.placard.core.viewer.ViewerSessionImpl
import net.kyori.adventure.text.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal class TabLayoutRenderer(
    private val engine: PlacardEngine,
) {
    private val compiledLayouts = ConcurrentHashMap<TabLayoutConfig, CompiledLayout>(4)
    private val groupSnapshots = ConcurrentHashMap<SnapshotKey, CachedGroupSnapshot>(4)
    private val overflowTemplates = ConcurrentHashMap<String, Template>(16)
    private val rosterVersion = AtomicLong(1L)

    fun onRosterChange() {
        rosterVersion.incrementAndGet()
        groupSnapshots.clear()
    }

    fun clearCaches() {
        compiledLayouts.clear()
        groupSnapshots.clear()
        overflowTemplates.clear()
        rosterVersion.incrementAndGet()
    }

    fun selectLayout(viewer: ViewerSession, config: TablistConfig): TabLayoutConfig? {
        if (config.layouts.isEmpty()) return null
        for (layout in config.layouts) {
            if (layout.condition.evaluate(viewer)) return layout
        }
        return null
    }

    fun tick(
        viewer: ViewerSession,
        config: TablistConfig,
        layout: TabLayoutConfig,
        state: LayoutViewerState,
        pendingAdded: MutableSet<UUID>?,
        tick: Long,
    ) {
        val slotCount = layout.slotCount
        val compiled = compiledLayout(layout)
        val snapshot = getGroupSnapshot(viewer, config, layout, compiled, tick)

        state.ensureBuffers(slotCount)
        val names = state.workNames
        val pings = state.workPings
        val skins = state.workSkins

        val defaultSkin = resolveSkin(layout.defaultSkin, viewer, null)
        for (i in 0 until slotCount) {
            names[i] = Component.empty()
            pings[i] = layout.emptySlotPing
            skins[i] = defaultSkin
        }

        val viewerCtx = RenderContext(viewer, tick)
        for (fixed in compiled.fixedSlots) {
            val visual = fixed.visualIndex
            names[visual] = fixed.template.render(viewerCtx)
            pings[visual] = fixed.ping
            skins[visual] = if (fixed.skinSpec != null) resolveSkin(fixed.skinSpec, viewer, null) else defaultSkin
        }

        val filledSlots = snapshot.filledSlots
        for (i in filledSlots.indices) {
            val entry = filledSlots[i]
            val visual = entry.visualIndex
            names[visual] = entry.displayName
            pings[visual] = entry.ping
            skins[visual] = entry.skin ?: defaultSkin
        }

        syncHiddenRealPlayers(viewer, snapshot, state, pendingAdded)

        val needFullSpawn = !state.active || state.spawnedCount != slotCount
        if (needFullSpawn) {
            if (state.spawnedCount > 0) {
                engine.packetBackend.tab.removeFakeEntries(viewer.uuid, slotUuids(state.spawnedCount))
            }
            val fakeEntries = ArrayList<TabFakeEntry>(slotCount)
            val lastNames = arrayOfNulls<Component>(slotCount)
            val lastPings = IntArray(slotCount)
            val lastSkinValues = arrayOfNulls<String>(slotCount)
            for (i in 0 until slotCount) {
                val comp = names[i] ?: Component.empty()
                val ping = pings[i]
                val skin = skins[i]
                val skinVal = skin?.textureValue
                lastNames[i] = comp
                lastPings[i] = ping
                lastSkinValues[i] = skinVal
                fakeEntries += TabFakeEntry(
                    uuid = SLOT_UUIDS[i],
                    name = SLOT_NAMES[i],
                    displayName = comp,
                    latency = ping,
                    listOrder = slotCount - i,
                    textureValue = skinVal,
                    textureSignature = skin?.textureSignature,
                )
            }
            engine.packetBackend.tab.addFakeEntries(viewer.uuid, fakeEntries)
            state.active = true
            state.spawnedCount = slotCount
            state.lastDisplayNames = lastNames
            state.lastPings = lastPings
            state.lastSkinValues = lastSkinValues
            return
        }

        var skinChangedUuids: ArrayList<UUID>? = null
        var skinReaddEntries: ArrayList<TabFakeEntry>? = null
        var updates: ArrayList<TabPlayerUpdate>? = null

        val lastNames = state.lastDisplayNames
        val lastPings = state.lastPings
        val lastSkinValues = state.lastSkinValues

        for (i in 0 until slotCount) {
            val nextName = names[i] ?: Component.empty()
            val nextPing = pings[i]
            val nextSkin = skins[i]
            val nextSkinVal = nextSkin?.textureValue

            if (lastSkinValues[i] != nextSkinVal) {
                if (skinChangedUuids == null) {
                    skinChangedUuids = ArrayList(4)
                    skinReaddEntries = ArrayList(4)
                }
                skinChangedUuids.add(SLOT_UUIDS[i])
                skinReaddEntries!!.add(
                    TabFakeEntry(
                        uuid = SLOT_UUIDS[i],
                        name = SLOT_NAMES[i],
                        displayName = nextName,
                        latency = nextPing,
                        listOrder = slotCount - i,
                        textureValue = nextSkinVal,
                        textureSignature = nextSkin?.textureSignature,
                    ),
                )
                lastSkinValues[i] = nextSkinVal
                lastNames[i] = nextName
                lastPings[i] = nextPing
                continue
            }

            val prevName = lastNames[i]
            val nameChanged = prevName == null || (prevName !== nextName && prevName != nextName)
            val pingChanged = lastPings[i] != nextPing
            if (nameChanged || pingChanged) {
                if (updates == null) {
                    updates = ArrayList(8)
                }
                updates.add(
                    TabPlayerUpdate(
                        target = SLOT_UUIDS[i],
                        displayName = if (nameChanged) nextName else null,
                        updateDisplayName = nameChanged,
                        latency = nextPing,
                        updateLatency = pingChanged,
                    ),
                )
                lastNames[i] = nextName
                lastPings[i] = nextPing
            }
        }

        if (skinChangedUuids != null) {
            engine.packetBackend.tab.removeFakeEntries(viewer.uuid, skinChangedUuids)
            engine.packetBackend.tab.addFakeEntries(viewer.uuid, skinReaddEntries!!)
        }
        if (updates != null) {
            engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, updates)
        }
    }

    fun deactivate(viewer: ViewerSession, state: LayoutViewerState, restoreListed: Boolean) {
        if (!state.active && state.hiddenRealPlayers.isEmpty()) return
        if (state.spawnedCount > 0) {
            engine.packetBackend.tab.removeFakeEntries(viewer.uuid, slotUuids(state.spawnedCount))
        }
        if (restoreListed && state.hiddenRealPlayers.isNotEmpty()) {
            engine.packetBackend.tab.setPlayersListed(viewer.uuid, state.hiddenRealPlayers.toList(), true)
        }
        state.active = false
        state.spawnedCount = 0
        state.lastRosterVersion = -1L
        state.lastDisplayNames = emptyArray()
        state.lastPings = IntArray(0)
        state.lastSkinValues = emptyArray()
        state.hiddenRealPlayers.clear()
    }

    private fun syncHiddenRealPlayers(
        viewer: ViewerSession,
        snapshot: CachedGroupSnapshot,
        state: LayoutViewerState,
        pendingAdded: MutableSet<UUID>?,
    ) {
        val hasPending = pendingAdded != null && pendingAdded.isNotEmpty()
        if (state.lastRosterVersion == snapshot.rosterVersion && !hasPending) return

        var toHide: ArrayList<UUID>? = null
        val allPlayers = snapshot.allPlayers
        for (i in allPlayers.indices) {
            val id = allPlayers[i].uuid
            val forced = pendingAdded != null && pendingAdded.remove(id)
            if (state.hiddenRealPlayers.add(id) || forced) {
                if (toHide == null) toHide = ArrayList(4)
                toHide.add(id)
            }
        }
        if (pendingAdded != null && pendingAdded.isNotEmpty()) {
            val iter = pendingAdded.iterator()
            while (iter.hasNext()) {
                val id = iter.next()
                if (id !in SLOT_UUID_SET) {
                    iter.remove()
                    state.hiddenRealPlayers.add(id)
                    if (toHide == null) toHide = ArrayList(4)
                    toHide.add(id)
                }
            }
        }
        if (state.hiddenRealPlayers.size > snapshot.onlineIds.size) {
            state.hiddenRealPlayers.retainAll(snapshot.onlineIds)
        }
        state.lastRosterVersion = snapshot.rosterVersion
        if (toHide != null) {
            engine.packetBackend.tab.setPlayersListed(viewer.uuid, toHide, false)
        }
    }

    private fun getGroupSnapshot(
        viewer: ViewerSession,
        config: TablistConfig,
        layout: TabLayoutConfig,
        compiled: CompiledLayout,
        tick: Long,
    ): CachedGroupSnapshot {
        val ver = rosterVersion.get()
        val supportsObjects = viewer.capabilities.supportsObjectComponents
        val key = SnapshotKey(layout, config.sortMode, config.sortPlaceholder, config.playerFormat, supportsObjects)
        val existing = groupSnapshots[key]
        if (existing != null && existing.tick == tick && existing.rosterVersion == ver) {
            return existing
        }
        if (groupSnapshots.size >= 32) {
            groupSnapshots.clear()
        }
        return checkNotNull(
            groupSnapshots.compute(key) { _, current ->
                if (current != null && current.tick == tick && current.rosterVersion == ver) {
                    return@compute current
                }
                buildGroupSnapshot(viewer, config, layout, compiled, tick, ver)
            },
        )
    }

    private fun buildGroupSnapshot(
        viewer: ViewerSession,
        config: TablistConfig,
        layout: TabLayoutConfig,
        compiled: CompiledLayout,
        tick: Long,
        rosterVer: Long,
    ): CachedGroupSnapshot {
        val allPlayers = sortedPlayers(config)
        val onlineIds = HashSet<UUID>((allPlayers.size * 4) / 3 + 1)
        for (i in allPlayers.indices) {
            onlineIds.add(allPlayers[i].uuid)
        }
        if (compiled.groups.isEmpty()) {
            return CachedGroupSnapshot(tick, rosterVer, allPlayers, onlineIds, emptyArray())
        }

        val slotCount = layout.slotCount
        val assigned = HashSet<UUID>((allPlayers.size * 4) / 3 + 1)
        val filled = ArrayList<FilledSlot>(minOf(allPlayers.size, slotCount))
        val defaultPlayerTemplate = engine.templates.compile(config.playerFormat.ifBlank { "<ph:player_name>" })
        val viewerCtx = RenderContext(viewer, tick)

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
            val overflowRaw = group.config.overflowText
            val hasOverflow = matching.size > visualSlots.size && overflowRaw != null && visualSlots.isNotEmpty()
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
                        skin = resolveSkin(null, viewer, target),
                    ),
                )
            }

            if (hasOverflow) {
                for (i in playerSlots until matching.size) {
                    assigned.add(matching[i].uuid)
                }
                val overflowTemplate = overflowRaw
                val remaining = matching.size - playerSlots
                val visual = visualSlots[visualSlots.size - 1]
                if (visual in 0 until slotCount) {
                    val substituted = overflowTemplate
                        .replace("<ph:remaining>", remaining.toString())
                        .replace("%remaining%", remaining.toString())
                    filled.add(
                        FilledSlot(
                            visualIndex = visual,
                            displayName = compileOverflow(substituted).render(viewerCtx),
                            ping = layout.emptySlotPing,
                            skin = null,
                        ),
                    )
                }
            }
        }

        return CachedGroupSnapshot(tick, rosterVer, allPlayers, onlineIds, filled.toTypedArray())
    }

    private fun compiledLayout(layout: TabLayoutConfig): CompiledLayout {
        if (compiledLayouts.size >= 32) {
            compiledLayouts.clear()
        }
        return compiledLayouts.computeIfAbsent(layout) { l ->
            val fixed = ArrayList<CompiledFixedSlot>(l.fixedSlots.size)
            for ((logicalSlot, spec) in l.fixedSlots) {
                if (logicalSlot !in 0 until l.slotCount) continue
                fixed.add(
                    CompiledFixedSlot(
                        visualIndex = l.visualIndex(logicalSlot),
                        template = engine.templates.compile(spec.text),
                        ping = spec.ping ?: l.emptySlotPing,
                        skinSpec = spec.skin,
                    ),
                )
            }
            val groups = Array(l.groups.size) { i ->
                val g = l.groups[i]
                CompiledGroup(
                    config = g,
                    visualSlots = IntArray(g.slots.size) { s -> l.visualIndex(g.slots[s]) },
                    formatTemplate = g.format?.let { engine.templates.compile(it) },
                )
            }
            CompiledLayout(fixed.toTypedArray(), groups)
        }
    }

    private fun sortedPlayers(config: TablistConfig): List<ViewerSession> {
        val raw = engine.viewers.all()
        val list = ArrayList<ViewerSession>(raw.size)
        list.addAll(raw)
        when (config.sortMode) {
            TabSortMode.ALPHABETICAL -> list.sortBy(::lowerNameOf)
            TabSortMode.PROFILE_PRIORITY -> list.sortWith(
                compareByDescending<ViewerSession> { it.activeProfile?.priority ?: Int.MIN_VALUE }
                    .thenBy(::lowerNameOf),
            )
            TabSortMode.GROUP_WEIGHT -> sortListByNumericPlaceholder(list, "group_weight")
            TabSortMode.PLACEHOLDER -> {
                val phKey = config.sortPlaceholder.trim().removePrefix("%").removeSuffix("%")
                if (phKey.isEmpty()) {
                    list.sortBy(::lowerNameOf)
                } else {
                    sortListByNumericPlaceholder(list, phKey)
                }
            }
            TabSortMode.NONE -> list.sortBy(::lowerNameOf)
        }
        return list
    }

    private fun sortListByNumericPlaceholder(list: ArrayList<ViewerSession>, phKey: String) {
        val scored = ArrayList<Pair<ViewerSession, Double>>(list.size)
        for (session in list) {
            val score = engine.placeholders.resolve(session, phKey)?.text?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
            scored.add(session to score)
        }
        scored.sortWith(
            compareByDescending<Pair<ViewerSession, Double>> { it.second }
                .thenBy { lowerNameOf(it.first) },
        )
        list.clear()
        for (pair in scored) list.add(pair.first)
    }

    private fun lowerNameOf(session: ViewerSession): String =
        (session as? ViewerSessionImpl)?.nameLower ?: session.name.lowercase()

    private fun resolveSkin(spec: String?, viewer: ViewerSession, target: ViewerSession?): SkinProfile? {
        if (target != null) {
            return engine.skinResolver.resolveOrSchedule(target.uuid.toString())
                ?: engine.skinResolver.resolveOrSchedule(target.name)
        }
        val trimmed = spec?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            trimmed.equals("self", ignoreCase = true) ->
                engine.skinResolver.resolveOrSchedule(viewer.uuid.toString())
                    ?: engine.skinResolver.resolveOrSchedule(viewer.name)
            trimmed.startsWith("player:", ignoreCase = true) ->
                engine.skinResolver.resolveOrSchedule(trimmed.substringAfter(':').trim())
            trimmed.startsWith("texture:", ignoreCase = true) -> {
                val payload = trimmed.substringAfter(':').trim()
                val idx = payload.indexOf(':')
                if (idx >= 0) {
                    SkinProfile(null, null, payload.substring(0, idx), payload.substring(idx + 1))
                } else {
                    SkinProfile(null, null, payload, null)
                }
            }
            else -> engine.skinResolver.resolveOrSchedule(trimmed)
        }
    }

    private fun resolvePing(target: ViewerSession): Int {
        val raw = engine.placeholders.resolve(target, "ping")?.text?.trim() ?: return 0
        return raw.toIntOrNull() ?: 0
    }

    private fun compileOverflow(raw: String): Template {
        if (overflowTemplates.size >= 128) {
            overflowTemplates.clear()
        }
        return overflowTemplates.computeIfAbsent(raw) { engine.templates.compile(it) }
    }

    private fun slotUuids(count: Int): List<UUID> =
        List(count) { SLOT_UUIDS[it] }

    private data class SnapshotKey(
        val layout: TabLayoutConfig,
        val sortMode: TabSortMode,
        val sortPlaceholder: String,
        val playerFormat: String,
        val supportsObjects: Boolean,
    )

    private class CompiledFixedSlot(
        val visualIndex: Int,
        val template: Template,
        val ping: Int,
        val skinSpec: String?,
    )

    private class CompiledGroup(
        val config: LayoutGroupConfig,
        val visualSlots: IntArray,
        val formatTemplate: Template?,
    )

    private class CompiledLayout(
        val fixedSlots: Array<CompiledFixedSlot>,
        val groups: Array<CompiledGroup>,
    )

    private class FilledSlot(
        val visualIndex: Int,
        val displayName: Component,
        val ping: Int,
        val skin: SkinProfile?,
    )

    private class CachedGroupSnapshot(
        val tick: Long,
        val rosterVersion: Long,
        val allPlayers: List<ViewerSession>,
        val onlineIds: Set<UUID>,
        val filledSlots: Array<FilledSlot>,
    )

    internal class LayoutViewerState(
        var active: Boolean = false,
        var spawnedCount: Int = 0,
        var lastRosterVersion: Long = -1L,
        var lastDisplayNames: Array<Component?> = emptyArray(),
        var lastPings: IntArray = IntArray(0),
        var lastSkinValues: Array<String?> = emptyArray(),
        val hiddenRealPlayers: MutableSet<UUID> = HashSet(),
        var workNames: Array<Component?> = emptyArray(),
        var workPings: IntArray = IntArray(0),
        var workSkins: Array<SkinProfile?> = emptyArray(),
    ) {
        fun ensureBuffers(size: Int) {
            if (workNames.size < size) {
                workNames = arrayOfNulls(size)
                workPings = IntArray(size)
                workSkins = arrayOfNulls(size)
            }
        }
    }

    internal companion object {
        val SLOT_UUIDS: Array<UUID> = Array(80) { i ->
            UUID(0x504C4344_4C415954L, i.toLong())
        }
        val SLOT_UUID_SET: Set<UUID> = SLOT_UUIDS.toHashSet()
        val SLOT_NAMES: Array<String> = Array(80) { i ->
            "~plcd_${i.toString().padStart(2, '0')}"
        }
    }
}
