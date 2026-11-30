package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.PacketBackend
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
}
