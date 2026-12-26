package cc.fraio.placard.surface.sidebar

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.module.ModuleContext
import cc.fraio.placard.api.placeholder.PlaceholderProvider
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.ObjectiveAction
import cc.fraio.placard.core.packet.PacketBackend
import cc.fraio.placard.core.packet.ScoreNumberFormat
import cc.fraio.placard.core.packet.ScoreboardPackets
import cc.fraio.placard.core.profile.SimpleProfile
import cc.fraio.placard.core.scheduler.ScheduledTask
import cc.fraio.placard.core.scheduler.Scheduler
import cc.fraio.placard.core.storage.HologramStorage
import cc.fraio.placard.core.storage.PlayerSettings
import cc.fraio.placard.core.storage.PlayerStorage
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import io.mockk.verifyOrder
import net.kyori.adventure.text.Component
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.logging.Logger

class SidebarSurfaceTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `diffs lines and enforces 15 line cap`() {
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.scoreboard } returns scoreboard

        val engine = createEngine(backend)

        var dynamicLine = "Line A"
        engine.placeholders.register(provider("dyn") { dynamicLine })

        val lines = (1..18).map { if (it == 1) "<ph:dyn>" else "Static $it" }
        val profile = SimpleProfile(
            "default",
            0,
            { true },
            mapOf("sidebar" to SidebarConfig(listOf(SidebarBoard("main", 0, { true }, "<aqua>Title", lines)))),
        )
        engine.profiles.register(profile)

        val surface = SidebarSurface(engine)
        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)

        surface.tick(viewer)
        verify(exactly = 1) { scoreboard.sendObjective(viewer.uuid, match { it.action == ObjectiveAction.CREATE }) }
        verify(exactly = 1) { scoreboard.displayObjective(viewer.uuid, "placard_sb", 1) }
        verify(exactly = 15) {
            scoreboard.sendScore(viewer.uuid, match { it.numberFormat == ScoreNumberFormat.Default })
        }

        surface.tick(viewer)
        verify(exactly = 15) { scoreboard.sendScore(viewer.uuid, any()) }

        dynamicLine = "Line B"
        surface.tick(viewer)
        verify(exactly = 16) { scoreboard.sendScore(viewer.uuid, any()) }

        surface.onExternalScoreboardConflict(viewer.uuid, "placard_sb")
        surface.tick(viewer)
        verify(exactly = 1) { scoreboard.displayObjective(viewer.uuid, "placard_sb", 1) }

        surface.onExternalScoreboardConflict(viewer.uuid, "other_sb")
        surface.tick(viewer)
        verify(exactly = 2) { scoreboard.displayObjective(viewer.uuid, "placard_sb", 1) }
    }

    @Test
    fun `config parse guards empty node and respects enabled and priority`() {
        val engine = createEngine(mockk(relaxed = true))

        val empty = BasicConfigurationNode.root()
        val emptyConfig = SidebarConfig.parse(empty, engine.conditions)
        assertTrue(emptyConfig != null && emptyConfig.boards.isEmpty())

        val disabled = BasicConfigurationNode.root().apply {
            node("enabled").set(false)
            node("title").set("Hidden")
        }
        assertNull(SidebarConfig.parse(disabled, engine.conditions))

        val single = BasicConfigurationNode.root().apply {
            node("title").set("<gold>Single")
            node("lines").setList(String::class.java, listOf("One"))
        }
        val singleConfig = SidebarConfig.parse(single, engine.conditions)
        assertEquals(listOf("default"), singleConfig?.boards?.map { it.id })

        val multi = BasicConfigurationNode.root().apply {
            node("boards", "low", "priority").set(1)
            node("boards", "high", "priority").set(10)
            node("boards", "off", "enabled").set(false)
        }
        val multiConfig = SidebarConfig.parse(multi, engine.conditions)
        assertEquals(listOf("high", "low"), multiConfig?.boards?.map { it.id })
    }

    @Test
    fun `dynamic fixed format updates objective without resending scores`() {
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.scoreboard } returns scoreboard

        val engine = createEngine(backend)
        var fmtValue = "10"
        engine.placeholders.register(provider("fmt") { fmtValue })

        val board = SidebarBoard(
            id = "fixed",
            title = "Title",
            lines = (1..15).map { "Line $it" },
            numberFormat = "fixed:<ph:fmt>",
        )
        engine.profiles.register(SimpleProfile("default", 0, { true }, mapOf("sidebar" to SidebarConfig(listOf(board)))))

        val surface = SidebarSurface(engine)
        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)

        surface.tick(viewer)
        verify(exactly = 15) {
            scoreboard.sendScore(viewer.uuid, match { it.numberFormat == ScoreNumberFormat.Default })
        }

        fmtValue = "20"
        surface.tick(viewer)
        verify(exactly = 1) {
            scoreboard.sendObjective(
                viewer.uuid,
                match {
                    it.action == ObjectiveAction.UPDATE &&
                        it.numberFormat == ScoreNumberFormat.Fixed(Component.text("20"))
                },
            )
        }
        verify(exactly = 15) { scoreboard.sendScore(viewer.uuid, any()) }
    }

    @Test
    fun `switches boards and resets extra scores when shrinking`() {
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.scoreboard } returns scoreboard

        val engine = createEngine(backend)
        var useHigh = true
        val highBoard = SidebarBoard("high", priority = 10, condition = { useHigh }, title = "High", lines = listOf("A", "B"))
        val lowBoard = SidebarBoard("low", priority = 0, condition = { true }, title = "Low", lines = listOf("1", "2", "3", "4", "5"))
        engine.profiles.register(
            SimpleProfile("default", 0, { true }, mapOf("sidebar" to SidebarConfig(listOf(lowBoard, highBoard).sortedByDescending { it.priority }))),
        )

        val surface = SidebarSurface(engine)
        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)

        useHigh = false
        surface.tick(viewer)
        verify(exactly = 5) { scoreboard.sendScore(viewer.uuid, any()) }

        useHigh = true
        surface.tick(viewer)
        verify(exactly = 1) { scoreboard.resetScore(viewer.uuid, "placard_sb", "plcd_l_2") }
        verify(exactly = 1) { scoreboard.resetScore(viewer.uuid, "placard_sb", "plcd_l_3") }
        verify(exactly = 1) { scoreboard.resetScore(viewer.uuid, "placard_sb", "plcd_l_4") }
    }

    @Test
    fun `toggle off and on and cleanupAll send remove and recreate packets`() {
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.scoreboard } returns scoreboard

        val engine = createEngine(backend)
        val board = SidebarBoard("main", title = "Static", lines = listOf("Line"))
        engine.profiles.register(SimpleProfile("default", 0, { true }, mapOf("sidebar" to SidebarConfig(listOf(board)))))

        val surface = SidebarSurface(engine)
        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)

        surface.tick(viewer)
        verify(exactly = 1) { scoreboard.sendObjective(viewer.uuid, match { it.action == ObjectiveAction.CREATE }) }

        viewer.setSurfaceEnabled("sidebar", false)
        surface.tick(viewer)
        verify(exactly = 1) { scoreboard.sendObjective(viewer.uuid, match { it.action == ObjectiveAction.REMOVE }) }

        viewer.setSurfaceEnabled("sidebar", true)
        surface.tick(viewer)
        verify(exactly = 2) { scoreboard.sendObjective(viewer.uuid, match { it.action == ObjectiveAction.CREATE }) }

        surface.cleanupAll()
        verify(exactly = 2) { scoreboard.sendObjective(viewer.uuid, match { it.action == ObjectiveAction.REMOVE }) }
    }

    @Test
    fun `conflict resync works across threads`() {
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.scoreboard } returns scoreboard

        val engine = createEngine(backend)
        val board = SidebarBoard("main", title = "Static", lines = listOf("Line"))
        engine.profiles.register(SimpleProfile("default", 0, { true }, mapOf("sidebar" to SidebarConfig(listOf(board)))))

        val surface = SidebarSurface(engine)
        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)
        surface.tick(viewer)

        val latch = CountDownLatch(1)
        Thread {
            surface.onExternalScoreboardConflict(viewer.uuid, "external_sb")
            latch.countDown()
        }.start()
        assertTrue(latch.await(2, TimeUnit.SECONDS))

        surface.tick(viewer)
        verify(exactly = 2) { scoreboard.displayObjective(viewer.uuid, "placard_sb", 1) }
    }

    @Test
    fun `module disable unregisters listener and surface before cleanupAll`() {
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.scoreboard } returns scoreboard

        val engine = spyk(createEngine(backend))
        val board = SidebarBoard("main", title = "Static", lines = listOf("Line"))
        engine.profiles.register(SimpleProfile("default", 0, { true }, mapOf("sidebar" to SidebarConfig(listOf(board)))))

        var registeredSurface: Surface? = null
        val module = SidebarModule()
        module.enable(object : ModuleContext {
            override val placard = engine
            override fun registerSurface(surface: Surface) {
                registeredSurface = surface
            }
        })

        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        val sbSurface = registeredSurface as SidebarSurface
        sbSurface.onViewerJoin(viewer)
        sbSurface.tick(viewer)

        module.disable()

        verifyOrder {
            backend.unregisterListener(sbSurface)
            engine.unregisterSurface("sidebar")
            scoreboard.sendObjective(viewer.uuid, match { it.action == ObjectiveAction.REMOVE })
        }
    }

    private fun provider(id: String, value: () -> String): PlaceholderProvider = object : PlaceholderProvider {
        override val id: String = id
        override val affinity: ThreadAffinity = ThreadAffinity.ANY
        override fun resolve(viewer: ViewerSession, args: String) = PlaceholderValue(value())
    }

    private fun createEngine(backend: PacketBackend): PlacardEngine {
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
        return PlacardEngine(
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
    }
}
