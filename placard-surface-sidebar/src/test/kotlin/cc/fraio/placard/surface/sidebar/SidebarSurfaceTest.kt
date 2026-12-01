package cc.fraio.placard.surface.sidebar

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.ObjectiveAction
import cc.fraio.placard.core.packet.PacketBackend
import cc.fraio.placard.core.packet.ScoreboardPackets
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

class SidebarSurfaceTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `diffs lines and enforces 15 line cap`() {
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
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

        var dynamicLine = "Line A"
        engine.placeholders.register(object : cc.fraio.placard.api.placeholder.PlaceholderProvider {
            override val id: String = "dyn"
            override val affinity = cc.fraio.placard.api.placeholder.ThreadAffinity.ANY
            override fun resolve(viewer: cc.fraio.placard.api.viewer.ViewerSession, args: String) =
                cc.fraio.placard.api.placeholder.PlaceholderValue(dynamicLine)
        })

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
        verify(exactly = 15) { scoreboard.sendScore(viewer.uuid, any()) }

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
}
