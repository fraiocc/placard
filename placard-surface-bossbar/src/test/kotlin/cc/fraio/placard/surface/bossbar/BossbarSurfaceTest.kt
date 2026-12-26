package cc.fraio.placard.surface.bossbar

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.module.ModuleContext
import cc.fraio.placard.api.placeholder.PlaceholderProvider
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.BossBarColor
import cc.fraio.placard.core.packet.BossBarFlag
import cc.fraio.placard.core.packet.BossBarOverlay
import cc.fraio.placard.core.packet.BossBarPackets
import cc.fraio.placard.core.packet.BossBarSpec
import cc.fraio.placard.core.packet.PacketBackend
import cc.fraio.placard.core.profile.SimpleProfile
import cc.fraio.placard.core.scheduler.ScheduledTask
import cc.fraio.placard.core.scheduler.Scheduler
import cc.fraio.placard.core.storage.HologramStorage
import cc.fraio.placard.core.storage.PlayerSettings
import cc.fraio.placard.core.storage.PlayerStorage
import cc.fraio.placard.core.text.plainText
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.logging.Logger

class BossbarSurfaceTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `adds multiple bars, diffs title progress and style, and cleans up on disable and quit`() {
        val bossbars = mockk<BossBarPackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.bossbars } returns bossbars

        val engine = createEngine(backend)

        var titleText = "Welcome"
        var pctText = "50"
        var colorText = "BLUE"
        var showSecondary = true

        engine.placeholders.register(provider("title") { titleText })
        engine.placeholders.register(provider("pct") { pctText })
        engine.placeholders.register(provider("color") { colorText })

        val config = BossbarConfig(
            listOf(
                BossbarDefinition(
                    id = "main",
                    priority = 10,
                    condition = { true },
                    text = "<ph:title>",
                    progress = "<ph:pct>",
                    color = "<ph:color>",
                    overlay = "NOTCHED_10",
                    flags = setOf(BossBarFlag.DARKEN_SCREEN),
                ),
                BossbarDefinition(
                    id = "event",
                    priority = 5,
                    condition = { showSecondary },
                    text = "<gold>Event",
                    progress = "1.0",
                    color = "YELLOW",
                    overlay = "PROGRESS",
                ),
            ),
        )
        engine.profiles.register(SimpleProfile("default", 0, { true }, mapOf("bossbar" to config)))

        val surface = BossbarSurface(engine)
        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)

        surface.tick(viewer)
        verify(exactly = 2) { bossbars.add(viewer.uuid, any()) }
        verify(exactly = 1) {
            bossbars.add(
                viewer.uuid,
                match {
                    it.progress == 0.5f &&
                        it.color == BossBarColor.BLUE &&
                        it.overlay == BossBarOverlay.NOTCHED_10 &&
                        it.flags == setOf(BossBarFlag.DARKEN_SCREEN)
                },
            )
        }

        surface.tick(viewer)
        verify(exactly = 2) { bossbars.add(viewer.uuid, any()) }
        verify(exactly = 0) { bossbars.updateTitle(any(), any(), any()) }
        verify(exactly = 0) { bossbars.updateProgress(any(), any(), any()) }
        verify(exactly = 0) { bossbars.updateStyle(any(), any(), any(), any()) }

        titleText = "Updated"
        pctText = "75"
        colorText = "RED"
        surface.tick(viewer)
        verify(exactly = 1) { bossbars.updateTitle(viewer.uuid, any(), any()) }
        verify(exactly = 1) { bossbars.updateProgress(viewer.uuid, any(), 0.75f) }
        verify(exactly = 1) { bossbars.updateStyle(viewer.uuid, any(), BossBarColor.RED, BossBarOverlay.NOTCHED_10) }

        showSecondary = false
        surface.tick(viewer)
        verify(exactly = 1) { bossbars.remove(viewer.uuid, any()) }

        viewer.setSurfaceEnabled("bossbar", false)
        surface.tick(viewer)
        verify(exactly = 2) { bossbars.remove(viewer.uuid, any()) }

        viewer.setSurfaceEnabled("bossbar", true)
        surface.tick(viewer)
        verify(exactly = 3) { bossbars.add(viewer.uuid, any()) }

        surface.onViewerQuit(viewer)
        verify(exactly = 3) { bossbars.remove(viewer.uuid, any()) }
    }

    @Test
    fun `preserves descending priority order when higher priority bar appears`() {
        val bossbars = mockk<BossBarPackets>(relaxed = true)
        val addedTitles = mutableListOf<String>()
        val removedUuids = mutableListOf<UUID>()
        val activeByTitle = mutableMapOf<String, UUID>()
        every { bossbars.add(any(), any()) } answers {
            val spec = secondArg<BossBarSpec>()
            val title = spec.title.plainText()
            addedTitles += title
            activeByTitle[title] = spec.uuid
        }
        every { bossbars.remove(any(), any()) } answers {
            removedUuids += secondArg<UUID>()
        }

        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.bossbars } returns bossbars

        val engine = createEngine(backend)
        var showEvent = false
        var showMid = false

        val config = BossbarConfig(
            listOf(
                BossbarDefinition(id = "event", priority = 20, condition = { showEvent }, text = "Event"),
                BossbarDefinition(id = "mid", priority = 15, condition = { showMid }, text = "Mid"),
                BossbarDefinition(id = "welcome", priority = 10, condition = { true }, text = "Welcome"),
            ),
        )
        engine.profiles.register(SimpleProfile("default", 0, { true }, mapOf("bossbar" to config)))

        val surface = BossbarSurface(engine)
        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)

        surface.tick(viewer)
        assertEquals(listOf("Welcome"), addedTitles)

        val welcomeUuid1 = activeByTitle["Welcome"]!!
        addedTitles.clear()
        removedUuids.clear()
        showEvent = true
        surface.tick(viewer)
        assertEquals(listOf(welcomeUuid1), removedUuids)
        assertEquals(listOf("Event", "Welcome"), addedTitles)

        val welcomeUuid2 = activeByTitle["Welcome"]!!
        addedTitles.clear()
        removedUuids.clear()
        showMid = true
        surface.tick(viewer)
        assertEquals(listOf(welcomeUuid2), removedUuids)
        assertEquals(listOf("Mid", "Welcome"), addedTitles)
    }

    @Test
    fun `parses progress edge cases and bypasses epsilon at exact zero and one`() {
        val bossbars = mockk<BossBarPackets>(relaxed = true)
        val progressUpdates = mutableListOf<Float>()
        every { bossbars.updateProgress(any(), any(), any()) } answers {
            progressUpdates += thirdArg<Float>()
        }
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.bossbars } returns bossbars

        val engine = createEngine(backend)
        var rawPct = "50%"
        engine.placeholders.register(provider("pct") { rawPct })

        val config = BossbarConfig(
            listOf(
                BossbarDefinition(
                    id = "bar",
                    text = "Progress",
                    progress = "<ph:pct>",
                ),
            ),
        )
        engine.profiles.register(SimpleProfile("default", 0, { true }, mapOf("bossbar" to config)))

        val surface = BossbarSurface(engine)
        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)

        surface.tick(viewer)
        verify(exactly = 1) { bossbars.add(viewer.uuid, match { it.progress == 0.5f }) }

        // "1" stays on 0..100 integer scale (0.01f) instead of jumping to 1.0f
        rawPct = "1"
        surface.tick(viewer)
        // Exact 0f bypasses PROGRESS_EPSILON from 0.0004f
        rawPct = "0.0004"
        surface.tick(viewer)
        rawPct = "0"
        surface.tick(viewer)
        // Exact 1f bypasses PROGRESS_EPSILON from 0.9996f
        rawPct = "0.9996"
        surface.tick(viewer)
        rawPct = "1.0"
        surface.tick(viewer)
        // Integer "100" -> 1.0f, then "0.5" -> 0.5f, then "NaN" -> 1.0f
        rawPct = "0.5"
        surface.tick(viewer)
        rawPct = "NaN"
        surface.tick(viewer)
        rawPct = "0.25"
        surface.tick(viewer)
        rawPct = "100"
        surface.tick(viewer)

        assertEquals(listOf(0.01f, 0.0004f, 0f, 0.9996f, 1f, 0.5f, 1f, 0.25f, 1f), progressUpdates)
    }

    @Test
    fun `updates overlay and flags independently and cleanupAll removes bars`() {
        val bossbars = mockk<BossBarPackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.bossbars } returns bossbars

        val engine = createEngine(backend)
        var overlayText = "PROGRESS"
        engine.placeholders.register(provider("ov") { overlayText })

        val bar1 = BossbarDefinition(
            id = "main",
            text = "Main",
            overlay = "<ph:ov>",
            flags = emptySet(),
        )
        val bar2 = BossbarDefinition(
            id = "main",
            text = "Main",
            overlay = "<ph:ov>",
            flags = setOf(BossBarFlag.PLAY_BOSS_MUSIC),
        )
        engine.profiles.register(SimpleProfile("default", 0, { true }, mapOf("bossbar" to BossbarConfig(listOf(bar1)))))

        val surface = BossbarSurface(engine)
        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)
        surface.tick(viewer)

        overlayText = "NOTCHED_6"
        surface.tick(viewer)
        verify(exactly = 1) { bossbars.updateStyle(viewer.uuid, any(), BossBarColor.PURPLE, BossBarOverlay.NOTCHED_6) }

        engine.profiles.register(SimpleProfile("default", 0, { true }, mapOf("bossbar" to BossbarConfig(listOf(bar2)))))
        engine.reevaluateProfile(viewer, force = true)
        surface.tick(viewer)
        verify(exactly = 1) { bossbars.updateFlags(viewer.uuid, any(), setOf(BossBarFlag.PLAY_BOSS_MUSIC)) }

        surface.cleanupAll()
        verify(exactly = 1) { bossbars.remove(viewer.uuid, any()) }
    }

    @Test
    fun `module disable unregisters surface before cleanupAll`() {
        val bossbars = mockk<BossBarPackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.bossbars } returns bossbars

        val engine = spyk(createEngine(backend))
        val config = BossbarConfig(listOf(BossbarDefinition(id = "main", text = "Main")))
        engine.profiles.register(SimpleProfile("default", 0, { true }, mapOf("bossbar" to config)))

        var registeredSurface: Surface? = null
        val module = BossbarModule()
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
        val bbSurface = registeredSurface as BossbarSurface
        bbSurface.onViewerJoin(viewer)
        bbSurface.tick(viewer)

        module.disable()

        verifyOrder {
            engine.unregisterSurface("bossbar")
            bossbars.remove(viewer.uuid, any())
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
