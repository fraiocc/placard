package cc.fraio.placard.surface.bossbar

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.placeholder.PlaceholderProvider
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.BossBarColor
import cc.fraio.placard.core.packet.BossBarFlag
import cc.fraio.placard.core.packet.BossBarOverlay
import cc.fraio.placard.core.packet.BossBarPackets
import cc.fraio.placard.core.packet.PacketBackend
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

        // Unchanged tick sends zero packets.
        surface.tick(viewer)
        verify(exactly = 2) { bossbars.add(viewer.uuid, any()) }
        verify(exactly = 0) { bossbars.updateTitle(any(), any(), any()) }
        verify(exactly = 0) { bossbars.updateProgress(any(), any(), any()) }
        verify(exactly = 0) { bossbars.updateStyle(any(), any(), any(), any()) }

        // Dynamic updates send only minimal diff packets.
        titleText = "Updated"
        pctText = "75"
        colorText = "RED"
        surface.tick(viewer)
        verify(exactly = 1) { bossbars.updateTitle(viewer.uuid, any(), any()) }
        verify(exactly = 1) { bossbars.updateProgress(viewer.uuid, any(), 0.75f) }
        verify(exactly = 1) { bossbars.updateStyle(viewer.uuid, any(), BossBarColor.RED, BossBarOverlay.NOTCHED_10) }

        // Secondary bar hidden when condition becomes false.
        showSecondary = false
        surface.tick(viewer)
        verify(exactly = 1) { bossbars.remove(viewer.uuid, any()) }

        // Disabling surface removes remaining active bar.
        viewer.setSurfaceEnabled("bossbar", false)
        surface.tick(viewer)
        verify(exactly = 2) { bossbars.remove(viewer.uuid, any()) }

        // Re-enabling re-adds active bar, and quit removes it.
        viewer.setSurfaceEnabled("bossbar", true)
        surface.tick(viewer)
        verify(exactly = 3) { bossbars.add(viewer.uuid, any()) }

        surface.onViewerQuit(viewer)
        verify(exactly = 3) { bossbars.remove(viewer.uuid, any()) }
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
