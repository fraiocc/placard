package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.TabFakeEntry
import cc.fraio.placard.core.packet.TabPlayerUpdate
import cc.fraio.placard.core.text.SkinProfile
import net.kyori.adventure.text.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class TabLayoutRenderer(
    private val engine: PlacardEngine,
) {
    private val templateCache = ConcurrentHashMap<String, Template>()

    fun clearCaches() {
        templateCache.clear()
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
        val names = arrayOfNulls<Component>(slotCount)
        val pings = IntArray(slotCount) { layout.emptySlotPing }
        val skins = arrayOfNulls<SkinProfile>(slotCount)
        val defaultSkin = resolveSkin(layout.defaultSkin, viewer, null)
        for (i in 0 until slotCount) {
            names[i] = Component.empty()
            skins[i] = defaultSkin
        }

        val viewerCtx = RenderContext(viewer, tick)
        for ((logicalSlot, fixed) in layout.fixedSlots) {
            if (logicalSlot !in 0 until slotCount) continue
            val visual = layout.visualIndex(logicalSlot)
            names[visual] = compile(fixed.text).render(viewerCtx)
            pings[visual] = fixed.ping ?: layout.emptySlotPing
            skins[visual] = if (fixed.skin != null) resolveSkin(fixed.skin, viewer, null) else defaultSkin
        }

        val allPlayers = sortedPlayers(config)
        val assigned = HashSet<UUID>(allPlayers.size)
        for (group in layout.groups) {
            val matching = ArrayList<ViewerSession>()
            for (target in allPlayers) {
                if (target.uuid in assigned) continue
                if (group.condition.evaluate(target)) {
                    matching += target
                }
            }
            if (matching.isEmpty()) continue

            val slots = group.slots
            val hasOverflow = matching.size > slots.size && group.overflowText != null && slots.isNotEmpty()
            val playerSlots = if (hasOverflow) slots.size - 1 else minOf(matching.size, slots.size)
            val formatTemplate = compile(group.format ?: config.playerFormat)

            for (i in 0 until playerSlots) {
                val target = matching[i]
                assigned += target.uuid
                val visual = layout.visualIndex(slots[i])
                if (visual !in 0 until slotCount) continue
                val targetCtx = RenderContext(viewer, tick, target.uuid)
                names[visual] = formatTemplate.render(targetCtx)
                pings[visual] = resolvePing(target)
                skins[visual] = resolveSkin(null, viewer, target) ?: defaultSkin
            }

            if (hasOverflow) {
                val overflowTemplate = group.overflowText
                val remaining = matching.size - playerSlots
                val visual = layout.visualIndex(slots[slots.size - 1])
                if (visual in 0 until slotCount) {
                    val rawOverflow = overflowTemplate
                        .replace("<ph:remaining>", remaining.toString())
                        .replace("%remaining%", remaining.toString())
                    names[visual] = compile(rawOverflow).render(viewerCtx)
                    pings[visual] = layout.emptySlotPing
                    skins[visual] = defaultSkin
                }
            }
        }

        syncHiddenRealPlayers(viewer, allPlayers, state, pendingAdded)

        val needFullSpawn = !state.active || state.spawnedCount != slotCount
        if (needFullSpawn) {
            if (state.spawnedCount > 0) {
                engine.packetBackend.tab.removeFakeEntries(viewer.uuid, slotUuids(state.spawnedCount))
            }
            val fakeEntries = ArrayList<TabFakeEntry>(slotCount)
            val skinValues = arrayOfNulls<String>(slotCount)
            for (i in 0 until slotCount) {
                val skin = skins[i]
                skinValues[i] = skin?.textureValue
                fakeEntries += TabFakeEntry(
                    uuid = SLOT_UUIDS[i],
                    name = SLOT_NAMES[i],
                    displayName = names[i] ?: Component.empty(),
                    latency = pings[i],
                    listOrder = slotCount - i,
                    textureValue = skin?.textureValue,
                    textureSignature = skin?.textureSignature,
                )
            }
            engine.packetBackend.tab.addFakeEntries(viewer.uuid, fakeEntries)
            state.active = true
            state.spawnedCount = slotCount
            state.lastDisplayNames = names
            state.lastPings = pings
            state.lastSkinValues = skinValues
            return
        }

        val skinChangedUuids = ArrayList<UUID>()
        val skinReaddEntries = ArrayList<TabFakeEntry>()
        val updates = ArrayList<TabPlayerUpdate>()

        for (i in 0 until slotCount) {
            val nextName = names[i] ?: Component.empty()
            val nextPing = pings[i]
            val nextSkin = skins[i]
            val nextSkinVal = nextSkin?.textureValue

            if (state.lastSkinValues[i] != nextSkinVal) {
                skinChangedUuids += SLOT_UUIDS[i]
                skinReaddEntries += TabFakeEntry(
                    uuid = SLOT_UUIDS[i],
                    name = SLOT_NAMES[i],
                    displayName = nextName,
                    latency = nextPing,
                    listOrder = slotCount - i,
                    textureValue = nextSkinVal,
                    textureSignature = nextSkin?.textureSignature,
                )
                state.lastSkinValues[i] = nextSkinVal
                state.lastDisplayNames[i] = nextName
                state.lastPings[i] = nextPing
                continue
            }

            val prevName = state.lastDisplayNames[i]
            val nameChanged = prevName == null || (prevName !== nextName && prevName != nextName)
            val pingChanged = state.lastPings[i] != nextPing
            if (nameChanged || pingChanged) {
                updates += TabPlayerUpdate(
                    target = SLOT_UUIDS[i],
                    displayName = if (nameChanged) nextName else null,
                    updateDisplayName = nameChanged,
                    latency = nextPing,
                    updateLatency = pingChanged,
                )
                state.lastDisplayNames[i] = nextName
                state.lastPings[i] = nextPing
            }
        }

        if (skinChangedUuids.isNotEmpty()) {
            engine.packetBackend.tab.removeFakeEntries(viewer.uuid, skinChangedUuids)
            engine.packetBackend.tab.addFakeEntries(viewer.uuid, skinReaddEntries)
        }
        if (updates.isNotEmpty()) {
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
        state.lastDisplayNames = emptyArray()
        state.lastPings = IntArray(0)
        state.lastSkinValues = emptyArray()
        state.hiddenRealPlayers.clear()
    }

    private fun syncHiddenRealPlayers(
        viewer: ViewerSession,
        allPlayers: List<ViewerSession>,
        state: LayoutViewerState,
        pendingAdded: MutableSet<UUID>?,
    ) {
        val toHide = ArrayList<UUID>()
        val onlineIds = HashSet<UUID>(allPlayers.size)
        for (p in allPlayers) {
            onlineIds += p.uuid
            val forced = pendingAdded != null && pendingAdded.remove(p.uuid)
            if (state.hiddenRealPlayers.add(p.uuid) || forced) {
                toHide += p.uuid
            }
        }
        if (pendingAdded != null && pendingAdded.isNotEmpty()) {
            val iter = pendingAdded.iterator()
            while (iter.hasNext()) {
                val id = iter.next()
                if (id !in SLOT_UUID_SET) {
                    iter.remove()
                    state.hiddenRealPlayers.add(id)
                    toHide += id
                }
            }
        }
        state.hiddenRealPlayers.retainAll(onlineIds)
        if (toHide.isNotEmpty()) {
            engine.packetBackend.tab.setPlayersListed(viewer.uuid, toHide, false)
        }
    }

    private fun sortedPlayers(config: TablistConfig): List<ViewerSession> {
        val raw = engine.viewers.all()
        val list = if (raw is List<*>) {
            @Suppress("UNCHECKED_CAST")
            ArrayList(raw as List<ViewerSession>)
        } else {
            ArrayList(raw)
        }
        when (config.sortMode) {
            TabSortMode.ALPHABETICAL -> list.sortBy { it.name.lowercase() }
            TabSortMode.PROFILE_PRIORITY -> list.sortWith(
                compareByDescending<ViewerSession> { it.activeProfile?.priority ?: Int.MIN_VALUE }
                    .thenBy { it.name.lowercase() },
            )
            TabSortMode.NONE, TabSortMode.PLACEHOLDER -> list.sortBy { it.name.lowercase() }
        }
        return list
    }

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

    private fun compile(raw: String): Template {
        if (templateCache.size >= 512) {
            templateCache.clear()
        }
        return templateCache.computeIfAbsent(raw) { engine.templates.compile(it) }
    }

    private fun slotUuids(count: Int): List<UUID> =
        List(count) { SLOT_UUIDS[it] }

    internal class LayoutViewerState(
        var active: Boolean = false,
        var spawnedCount: Int = 0,
        var lastDisplayNames: Array<Component?> = emptyArray(),
        var lastPings: IntArray = IntArray(0),
        var lastSkinValues: Array<String?> = emptyArray(),
        val hiddenRealPlayers: MutableSet<UUID> = HashSet(),
    )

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
