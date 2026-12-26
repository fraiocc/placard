package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.TabFakeEntry
import cc.fraio.placard.core.packet.TabPlayerUpdate
import cc.fraio.placard.core.text.SkinProfile
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextReplacementConfig
import java.util.UUID

internal class TabLayoutRenderer(
    private val engine: PlacardEngine,
    private val surfaceId: String = "tablist",
) {
    private val snapshotCache = TabLayoutSnapshotCache(engine, surfaceId)

    fun onRosterChange() {
        snapshotCache.onRosterChange()
    }

    fun clearCaches() {
        snapshotCache.clear()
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
        val compiled = TabLayoutCompiler.compile(layout, engine.templates)
        val snapshot = snapshotCache.getSnapshot(viewer, config, layout, compiled, tick)

        state.ensureBuffers(slotCount)
        val names = state.workNames
        val pings = state.workPings
        val skins = state.workSkins

        val onSkinResolved: () -> Unit = {
            engine.viewers.get(viewer.uuid)?.markDirty(surfaceId)
        }
        val defaultSkin = compiled.defaultStaticSkin ?: resolveSkinSpec(layout.defaultSkin, viewer, onSkinResolved)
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
            skins[visual] = fixed.staticSkin
                ?: if (fixed.skinSpec != null) resolveSkinSpec(fixed.skinSpec, viewer, onSkinResolved) else defaultSkin
        }

        val filledSlots = snapshot.filledSlots
        for (i in filledSlots.indices) {
            val entry = filledSlots[i]
            val visual = entry.visualIndex
            names[visual] = entry.displayName
            pings[visual] = entry.ping
            skins[visual] = entry.skin ?: defaultSkin
        }

        val overflowSlots = snapshot.overflowSlots
        for (i in overflowSlots.indices) {
            val overflow = overflowSlots[i]
            val visual = overflow.visualIndex
            val rendered = overflow.template.render(viewerCtx).replaceText(
                TextReplacementConfig.builder()
                    .matchLiteral(TabLayoutCompiler.REMAINING_SENTINEL)
                    .replacement(overflow.remaining.toString())
                    .build(),
            )
            names[visual] = rendered
            pings[visual] = layout.emptySlotPing
            skins[visual] = defaultSkin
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
            val lastSkinSignatures = arrayOfNulls<String>(slotCount)
            for (i in 0 until slotCount) {
                val comp = names[i] ?: Component.empty()
                val ping = pings[i]
                val skin = skins[i]
                val skinVal = skin?.textureValue
                val skinSig = skin?.textureSignature
                lastNames[i] = comp
                lastPings[i] = ping
                lastSkinValues[i] = skinVal
                lastSkinSignatures[i] = skinSig
                fakeEntries += TabFakeEntry(
                    uuid = SLOT_UUIDS[i],
                    name = SLOT_NAMES[i],
                    displayName = comp,
                    latency = ping,
                    listOrder = slotCount - i,
                    textureValue = skinVal,
                    textureSignature = skinSig,
                )
            }
            engine.packetBackend.tab.addFakeEntries(viewer.uuid, fakeEntries)
            state.active = true
            state.spawnedCount = slotCount
            state.lastDisplayNames = lastNames
            state.lastPings = lastPings
            state.lastSkinValues = lastSkinValues
            state.lastSkinSignatures = lastSkinSignatures
            return
        }

        var skinChangedUuids: ArrayList<UUID>? = null
        var skinReaddEntries: ArrayList<TabFakeEntry>? = null
        var updates: ArrayList<TabPlayerUpdate>? = null

        val lastNames = state.lastDisplayNames
        val lastPings = state.lastPings
        val lastSkinValues = state.lastSkinValues
        val lastSkinSignatures = state.lastSkinSignatures

        for (i in 0 until slotCount) {
            val nextName = names[i] ?: Component.empty()
            val nextPing = pings[i]
            val nextSkin = skins[i]
            val nextSkinVal = nextSkin?.textureValue
            val nextSkinSig = nextSkin?.textureSignature

            if (lastSkinValues[i] != nextSkinVal || lastSkinSignatures[i] != nextSkinSig) {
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
                        textureSignature = nextSkinSig,
                    ),
                )
                lastSkinValues[i] = nextSkinVal
                lastSkinSignatures[i] = nextSkinSig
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
        if (!state.active && state.hiddenRealPlayers.isEmpty() && state.hiddenExternalEntries.isEmpty()) return
        if (state.spawnedCount > 0) {
            engine.packetBackend.tab.removeFakeEntries(viewer.uuid, slotUuids(state.spawnedCount))
        }
        if (restoreListed && (state.hiddenRealPlayers.isNotEmpty() || state.hiddenExternalEntries.isNotEmpty())) {
            val toRestore = ArrayList<UUID>(state.hiddenRealPlayers.size + state.hiddenExternalEntries.size)
            for (id in state.hiddenRealPlayers) {
                if (engine.viewers.get(id) != null) {
                    toRestore.add(id)
                }
            }
            for (id in state.hiddenExternalEntries) {
                toRestore.add(id)
            }
            if (toRestore.isNotEmpty()) {
                engine.packetBackend.tab.setPlayersListed(viewer.uuid, toRestore, true)
            }
        }
        state.active = false
        state.spawnedCount = 0
        state.lastRosterVersion = -1L
        state.lastDisplayNames = emptyArray()
        state.lastPings = IntArray(0)
        state.lastSkinValues = emptyArray()
        state.lastSkinSignatures = emptyArray()
        state.hiddenRealPlayers.clear()
        state.hiddenExternalEntries.clear()
    }

    private fun syncHiddenRealPlayers(
        viewer: ViewerSession,
        snapshot: CachedGroupSnapshot,
        state: LayoutViewerState,
        pendingAdded: MutableSet<UUID>?,
    ) {
        val hasPending = pendingAdded != null && pendingAdded.isNotEmpty()
        if (state.lastRosterVersion == snapshot.rosterVersion && !hasPending) return

        state.hiddenRealPlayers.retainAll(snapshot.onlineIds)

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
                iter.remove()
                if (id in SLOT_UUID_SET) continue
                if (engine.viewers.get(id) == null) {
                    if (state.hiddenExternalEntries.size >= MAX_HIDDEN_EXTERNAL) {
                        val oldest = state.hiddenExternalEntries.iterator()
                        if (oldest.hasNext()) {
                            oldest.next()
                            oldest.remove()
                        }
                    }
                    state.hiddenExternalEntries.add(id)
                }
                if (toHide == null) toHide = ArrayList(4)
                toHide.add(id)
            }
        }
        state.lastRosterVersion = snapshot.rosterVersion
        if (toHide != null) {
            engine.packetBackend.tab.setPlayersListed(viewer.uuid, toHide, false)
        }
    }

    private fun resolveSkinSpec(spec: String?, viewer: ViewerSession, onResolved: () -> Unit): SkinProfile? {
        val trimmed = spec?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            trimmed.equals("self", ignoreCase = true) -> {
                val uuidKey = viewer.uuid.toString()
                engine.skinResolver.cached(uuidKey)
                    ?: engine.skinResolver.cached(viewer.name)
                    ?: engine.skinResolver.resolveOrSchedule(uuidKey, onResolved)
            }
            trimmed.startsWith("player:", ignoreCase = true) ->
                engine.skinResolver.resolveOrSchedule(trimmed.substringAfter(':').trim(), onResolved)
            trimmed.startsWith("texture:", ignoreCase = true) ->
                TabLayoutCompiler.parseStaticTextureSkin(trimmed)
            else ->
                engine.skinResolver.resolveOrSchedule(trimmed, onResolved)
        }
    }

    private fun slotUuids(count: Int): List<UUID> =
        SLOT_UUID_LIST.subList(0, count)

    internal class LayoutViewerState(
        @Volatile var active: Boolean = false,
        var spawnedCount: Int = 0,
        var lastRosterVersion: Long = -1L,
        var lastDisplayNames: Array<Component?> = emptyArray(),
        var lastPings: IntArray = IntArray(0),
        var lastSkinValues: Array<String?> = emptyArray(),
        var lastSkinSignatures: Array<String?> = emptyArray(),
        val hiddenRealPlayers: MutableSet<UUID> = HashSet(),
        val hiddenExternalEntries: MutableSet<UUID> = LinkedHashSet(),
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
        private const val MAX_HIDDEN_EXTERNAL = 256

        val SLOT_UUIDS: Array<UUID> = Array(80) { i ->
            UUID(0x504C4344_4C415954L, i.toLong())
        }
        val SLOT_UUID_LIST: List<UUID> = SLOT_UUIDS.asList()
        val SLOT_UUID_SET: Set<UUID> = SLOT_UUIDS.toHashSet()
        val SLOT_NAMES: Array<String> = Array(80) { i ->
            "~plcd_${i.toString().padStart(2, '0')}"
        }
    }
}
