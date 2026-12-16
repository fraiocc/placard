package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.placeholder.PlaceholderProvider
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.ObjectiveAction
import cc.fraio.placard.core.packet.ObjectiveRenderType
import cc.fraio.placard.core.packet.PacketBackend
import cc.fraio.placard.core.packet.ScoreNumberFormat
import cc.fraio.placard.core.packet.ScoreboardPackets
import cc.fraio.placard.core.packet.TabPackets
import cc.fraio.placard.core.profile.SimpleProfile
import cc.fraio.placard.core.scheduler.ScheduledTask
import cc.fraio.placard.core.scheduler.Scheduler
import cc.fraio.placard.core.storage.HologramStorage
import cc.fraio.placard.core.storage.PlayerSettings
import cc.fraio.placard.core.storage.PlayerStorage
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.logging.Logger

class TablistSurfaceTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `diffs header footer and uses list order on modern clients`() {
        val tab = mockk<TabPackets>(relaxed = true)
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.tab } returns tab
        every { backend.scoreboard } returns scoreboard

        val scheduler = object : Scheduler {
            override fun runPlayer(uuid: UUID, task: () -> Unit) = task()
            override fun runGlobal(task: () -> Unit) = task()
            override fun runAt(world: String, x: Double, y: Double, z: Double, task: () -> Unit) = task()
            override fun runAsync(task: () -> Unit) = task()
            override fun runPlayerTimer(uuid: UUID, delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask =
                mockk(relaxed = true)
            override fun runGlobalTimer(delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask =
                mockk(relaxed = true)
        }
        val playerStorage = object : PlayerStorage {
            override fun load(uuid: UUID) = CompletableFuture.completedFuture(PlayerSettings(uuid))
            override fun save(settings: PlayerSettings) = CompletableFuture.completedFuture<Void>(null)
            override fun close() {}
        }
        val holoStorage = object : HologramStorage {
            override fun loadAll() = CompletableFuture.completedFuture(emptyList<HologramDefinition>())
            override fun save(definition: HologramDefinition) = CompletableFuture.completedFuture<Void>(null)
            override fun delete(id: String) = CompletableFuture.completedFuture(true)
        }

        val engine = PlacardEngine(
            tempDir,
            Logger.getAnonymousLogger(),
            scheduler,
            backend,
            playerStorage,
            holoStorage,
            null,
            { _, _ -> true },
            { "world" },
        )

        val profile = SimpleProfile(
            "default",
            0,
            { true },
            mapOf(
                "tablist" to TablistConfig(
                    header = listOf("<aqua>Header"),
                    footer = listOf("<gray>Footer"),
                    playerFormat = "<white><ph:player_name>",
                    sortMode = TabSortMode.ALPHABETICAL,
                ),
            ),
        )
        engine.profiles.register(profile)

        val surface = TablistSurface(engine)
        val v1 = engine.handleViewerJoin(UUID.randomUUID(), "Bob", ViewerCapabilities(773, true, true, true, true, false))
        val v2 = engine.handleViewerJoin(UUID.randomUUID(), "Alice", ViewerCapabilities(773, true, true, true, true, false))
        surface.onViewerJoin(v1)
        surface.onViewerJoin(v2)

        surface.tick(v1)
        verify(exactly = 1) { tab.sendHeaderFooter(v1.uuid, any(), any()) }
        verify(exactly = 1) {
            tab.sendPlayerInfoBatch(
                v1.uuid,
                match { updates ->
                    updates.size == 2 &&
                        updates.any { it.target == v2.uuid && it.updateListOrder && it.listOrder == 2 } &&
                        updates.any { it.target == v1.uuid && it.updateListOrder && it.listOrder == 1 }
                },
            )
        }

        surface.tick(v1)
        verify(exactly = 1) { tab.sendHeaderFooter(v1.uuid, any(), any()) }
        verify(exactly = 1) { tab.sendPlayerInfoBatch(v1.uuid, any()) }

        surface.onPlayerInfoAdded(v1.uuid, listOf(v2.uuid))
        surface.tick(v1)
        verify(exactly = 2) { tab.sendPlayerInfoBatch(v1.uuid, any()) }
    }

    @Test
    fun `renders playerlist objective on slot 0 with render type, fancy format, conflict resync, and cleanup`() {
        val tab = mockk<TabPackets>(relaxed = true)
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.tab } returns tab
        every { backend.scoreboard } returns scoreboard

        val scheduler = object : Scheduler {
            override fun runPlayer(uuid: UUID, task: () -> Unit) = task()
            override fun runGlobal(task: () -> Unit) = task()
            override fun runAt(world: String, x: Double, y: Double, z: Double, task: () -> Unit) = task()
            override fun runAsync(task: () -> Unit) = task()
            override fun runPlayerTimer(uuid: UUID, delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask =
                mockk(relaxed = true)
            override fun runGlobalTimer(delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask =
                mockk(relaxed = true)
        }
        val playerStorage = object : PlayerStorage {
            override fun load(uuid: UUID) = CompletableFuture.completedFuture(PlayerSettings(uuid))
            override fun save(settings: PlayerSettings) = CompletableFuture.completedFuture<Void>(null)
            override fun close() {}
        }
        val holoStorage = object : HologramStorage {
            override fun loadAll() = CompletableFuture.completedFuture(emptyList<HologramDefinition>())
            override fun save(definition: HologramDefinition) = CompletableFuture.completedFuture<Void>(null)
            override fun delete(id: String) = CompletableFuture.completedFuture(true)
        }

        val engine = PlacardEngine(
            tempDir,
            Logger.getAnonymousLogger(),
            scheduler,
            backend,
            playerStorage,
            holoStorage,
            null,
            { _, _ -> true },
            { "world" },
        )
        engine.placeholders.register(object : PlaceholderProvider {
            override val id = "ping"
            override val affinity = ThreadAffinity.ANY
            override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue =
                PlaceholderValue(if (viewer.name == "Alice") "18" else "42")
        })

        val profile = SimpleProfile(
            "default",
            0,
            { true },
            mapOf(
                "tablist" to TablistConfig(
                    playerFormat = "<white><ph:player_name>",
                    objective = TabObjectiveConfig(
                        value = "<ph:ping>",
                        numberFormat = "fixed:<gray><ph:ping>ms",
                        renderType = ObjectiveRenderType.HEARTS,
                    ),
                ),
            ),
        )
        engine.profiles.register(profile)

        val surface = TablistSurface(engine)
        val v1 = engine.handleViewerJoin(UUID.randomUUID(), "Bob", ViewerCapabilities(773, true, true, true, true, false))
        val v2 = engine.handleViewerJoin(UUID.randomUUID(), "Alice", ViewerCapabilities(773, true, true, true, true, false))
        surface.onViewerJoin(v1)
        surface.onViewerJoin(v2)

        surface.tick(v1)
        verify(exactly = 1) {
            scoreboard.sendObjective(
                v1.uuid,
                match { it.name == "placard_tab" && it.action == ObjectiveAction.CREATE && it.renderType == ObjectiveRenderType.HEARTS },
            )
        }
        verify(exactly = 1) { scoreboard.displayObjective(v1.uuid, "placard_tab", 0) }
        verify(exactly = 1) {
            scoreboard.sendScore(
                v1.uuid,
                match { it.objective == "placard_tab" && it.entry == "Bob" && it.score == 42 && it.numberFormat is ScoreNumberFormat.Fixed },
            )
        }
        verify(exactly = 1) {
            scoreboard.sendScore(
                v1.uuid,
                match { it.objective == "placard_tab" && it.entry == "Alice" && it.score == 18 && it.numberFormat is ScoreNumberFormat.Fixed },
            )
        }

        surface.tick(v1)
        verify(exactly = 2) { scoreboard.sendScore(v1.uuid, any()) }

        surface.onExternalPlayerListObjectiveConflict(v1.uuid, "other_plugin")
        surface.tick(v1)
        verify(exactly = 2) { scoreboard.displayObjective(v1.uuid, "placard_tab", 0) }

        surface.onViewerQuit(v1)
        verify(exactly = 1) {
            scoreboard.sendObjective(
                v1.uuid,
                match { it.name == "placard_tab" && it.action == ObjectiveAction.REMOVE },
            )
        }
    }

    @Test
    fun `renders custom layout with fixed slots, player groups, overflow text, and restores listed players on toggle off`() {
        val tab = mockk<TabPackets>(relaxed = true)
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.tab } returns tab
        every { backend.scoreboard } returns scoreboard

        val scheduler = object : Scheduler {
            override fun runPlayer(uuid: UUID, task: () -> Unit) = task()
            override fun runGlobal(task: () -> Unit) = task()
            override fun runAt(world: String, x: Double, y: Double, z: Double, task: () -> Unit) = task()
            override fun runAsync(task: () -> Unit) = task()
            override fun runPlayerTimer(uuid: UUID, delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask =
                mockk(relaxed = true)
            override fun runGlobalTimer(delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask =
                mockk(relaxed = true)
        }
        val playerStorage = object : PlayerStorage {
            override fun load(uuid: UUID) = CompletableFuture.completedFuture(PlayerSettings(uuid))
            override fun save(settings: PlayerSettings) = CompletableFuture.completedFuture<Void>(null)
            override fun close() {}
        }
        val holoStorage = object : HologramStorage {
            override fun loadAll() = CompletableFuture.completedFuture(emptyList<HologramDefinition>())
            override fun save(definition: HologramDefinition) = CompletableFuture.completedFuture<Void>(null)
            override fun delete(id: String) = CompletableFuture.completedFuture(true)
        }

        val engine = PlacardEngine(
            tempDir,
            Logger.getAnonymousLogger(),
            scheduler,
            backend,
            playerStorage,
            holoStorage,
            null,
            { _, _ -> true },
            { "world" },
        )

        val layout = TabLayoutConfig(
            id = "default",
            slotCount = 4,
            emptySlotPing = 1000,
            fixedSlots = mapOf(
                0 to FixedSlotConfig(slot = 0, text = "<gold>SERVER", skin = "texture:BASE64TEX", ping = 0),
            ),
            groups = listOf(
                LayoutGroupConfig(
                    id = "players",
                    slots = intArrayOf(1, 2),
                    overflowText = "<gray>+<ph:remaining> more",
                ),
            ),
        )
        val profile = SimpleProfile(
            "default",
            0,
            { true },
            mapOf(
                "tablist" to TablistConfig(
                    playerFormat = "<white><ph:player_name>",
                    sortMode = TabSortMode.ALPHABETICAL,
                    layouts = listOf(layout),
                ),
            ),
        )
        engine.profiles.register(profile)

        val surface = TablistSurface(engine)
        val v1 = engine.handleViewerJoin(UUID.randomUUID(), "Alice", ViewerCapabilities(773, true, true, true, true, false))
        val v2 = engine.handleViewerJoin(UUID.randomUUID(), "Bob", ViewerCapabilities(773, true, true, true, true, false))
        val v3 = engine.handleViewerJoin(UUID.randomUUID(), "Charlie", ViewerCapabilities(773, true, true, true, true, false))
        surface.onViewerJoin(v1)
        surface.onViewerJoin(v2)
        surface.onViewerJoin(v3)

        surface.tick(v1)
        verify(exactly = 1) {
            tab.setPlayersListed(v1.uuid, match { it.size == 3 }, false)
        }
        verify(exactly = 1) {
            tab.addFakeEntries(
                v1.uuid,
                match { entries ->
                    entries.size == 4 &&
                        entries[0].textureValue == "BASE64TEX" &&
                        entries[0].latency == 0 &&
                        entries[3].latency == 1000
                },
            )
        }

        surface.tick(v1)
        verify(exactly = 1) { tab.addFakeEntries(v1.uuid, any()) }
        verify(exactly = 0) { tab.sendPlayerInfoBatch(v1.uuid, any()) }

        v1.setSurfaceEnabled("tablist", false)
        surface.tick(v1)
        verify(exactly = 1) { tab.removeFakeEntries(v1.uuid, match { it.size == 4 }) }
        verify(exactly = 1) { tab.setPlayersListed(v1.uuid, match { it.size == 3 }, true) }
    }

    @Test
    fun `omitted player-format leaves player names untouched while supporting header, footer, and sorting`() {
        val tab = mockk<TabPackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.tab } returns tab

        val scheduler = object : Scheduler {
            override fun runPlayer(uuid: UUID, task: () -> Unit) = task()
            override fun runGlobal(task: () -> Unit) = task()
            override fun runAt(world: String, x: Double, y: Double, z: Double, task: () -> Unit) = task()
            override fun runAsync(task: () -> Unit) = task()
            override fun runPlayerTimer(uuid: UUID, delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask = mockk(relaxed = true)
            override fun runGlobalTimer(delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask = mockk(relaxed = true)
        }
        val playerStorage = object : PlayerStorage {
            override fun load(uuid: UUID) = CompletableFuture.completedFuture(PlayerSettings(uuid))
            override fun save(settings: PlayerSettings) = CompletableFuture.completedFuture<Void>(null)
            override fun close() {}
        }
        val holoStorage = object : HologramStorage {
            override fun loadAll() = CompletableFuture.completedFuture(emptyList<HologramDefinition>())
            override fun save(definition: HologramDefinition) = CompletableFuture.completedFuture<Void>(null)
            override fun delete(id: String) = CompletableFuture.completedFuture(true)
        }
        val engine = PlacardEngine(
            tempDir,
            Logger.getAnonymousLogger(),
            scheduler,
            backend,
            playerStorage,
            holoStorage,
            null,
            { _, _ -> true },
            { "world" },
        )

        engine.profiles.register(
            SimpleProfile(
                "default",
                0,
                { true },
                mapOf(
                    "tablist" to TablistConfig(
                        header = listOf("<aqua>Header"),
                        footer = listOf("<gray>Footer"),
                        playerFormat = "",
                        sortMode = TabSortMode.ALPHABETICAL,
                    ),
                ),
            ),
        )

        val surface = TablistSurface(engine)
        val viewer = engine.handleViewerJoin(UUID.randomUUID(), "Alex", ViewerCapabilities(773, true, true, true, true, false))
        surface.onViewerJoin(viewer)
        surface.tick(viewer)

        verify(exactly = 1) { tab.sendHeaderFooter(viewer.uuid, any(), any()) }
        verify(exactly = 1) {
            tab.sendPlayerInfoBatch(
                viewer.uuid,
                match { list ->
                    list.size == 1 && !list[0].updateDisplayName && list[0].displayName == null && list[0].updateListOrder
                },
            )
        }
    }
}
