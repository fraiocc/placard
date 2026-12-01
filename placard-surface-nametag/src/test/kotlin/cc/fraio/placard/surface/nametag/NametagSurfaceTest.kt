package cc.fraio.placard.surface.nametag

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.AttributePackets
import cc.fraio.placard.core.packet.EntityPackets
import cc.fraio.placard.core.packet.PacketBackend
import cc.fraio.placard.core.packet.ScoreboardPackets
import cc.fraio.placard.core.packet.TeamAction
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

class NametagSurfaceTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `merges passengers and sends name_tag_distance on 26_2+ clients`() {
        val entities = mockk<EntityPackets>(relaxed = true)
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val attributes = mockk<AttributePackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.entities } returns entities
        every { backend.scoreboard } returns scoreboard
        every { backend.attributes } returns attributes
        every { backend.nextEntityId() } returns 5001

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

        val targetUuid = UUID.randomUUID()
        val targetState = TargetPlayerState(42, targetUuid, "Steve", 0.0, 64.0, 0.0, false, false, false)
        val surface = NametagSurface(engine) { if (it == targetUuid) targetState else null }

        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(775, true, true, true, true, supportsNameTagDistanceAttribute = true),
        )
        surface.onViewerJoin(viewer)
        surface.onEntitySpawn(viewer.uuid, 42, targetUuid)
        surface.tick(viewer)

        verify(exactly = 1) { attributes.sendEntityAttribute(viewer.uuid, 42, "minecraft:name_tag_distance", 0.0) }
        verify(exactly = 1) { entities.setPassengers(viewer.uuid, 42, match { it.contentEquals(intArrayOf(5001)) }) }

        surface.onPassengersSet(viewer.uuid, 42, intArrayOf(99))
        verify(exactly = 1) { entities.setPassengers(viewer.uuid, 42, match { it.contentEquals(intArrayOf(99, 5001)) }) }

        surface.onEntitiesDestroy(viewer.uuid, intArrayOf(42))
        verify(exactly = 1) { entities.destroy(viewer.uuid, match { it.contentEquals(intArrayOf(5001)) }) }
        verify(exactly = 1) { scoreboard.sendTeam(viewer.uuid, match { it.name == "plcd_h_42" && it.action == TeamAction.REMOVE }) }
    }

    @Test
    fun `cleans up teams and attributes when switching between DISPLAY and TEAM modes`() {
        val entities = mockk<EntityPackets>(relaxed = true)
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val attributes = mockk<AttributePackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.entities } returns entities
        every { backend.scoreboard } returns scoreboard
        every { backend.attributes } returns attributes
        var nextId = 6001
        every { backend.nextEntityId() } answers { nextId++ }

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

        val targetUuid = UUID.randomUUID()
        val targetState = TargetPlayerState(42, targetUuid, "Steve", 0.0, 64.0, 0.0, false, false, false, "world")
        val surface = NametagSurface(engine) { if (it == targetUuid) targetState else null }

        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(775, true, true, true, true, supportsNameTagDistanceAttribute = true),
        )
        surface.onViewerJoin(viewer)
        surface.onEntitySpawn(viewer.uuid, 42, targetUuid)
        surface.tick(viewer)

        viewer.activeProfile = SimpleProfile(
            "team",
            1,
            { true },
            mapOf("nametag" to NametagConfig(mode = NametagMode.TEAM, prefix = "[VIP] ")),
        )
        surface.tick(viewer)

        verify(exactly = 1) { scoreboard.sendTeam(viewer.uuid, match { it.name == "plcd_h_42" && it.action == TeamAction.REMOVE }) }
        verify(exactly = 1) { attributes.sendEntityAttribute(viewer.uuid, 42, "minecraft:name_tag_distance", 64.0) }
        verify(exactly = 1) { scoreboard.sendTeam(viewer.uuid, match { it.name == "plcd_t_42" && it.action == TeamAction.CREATE }) }

        viewer.activeProfile = SimpleProfile(
            "display",
            2,
            { true },
            mapOf("nametag" to NametagConfig(mode = NametagMode.DISPLAY)),
        )
        surface.tick(viewer)

        verify(exactly = 1) { scoreboard.sendTeam(viewer.uuid, match { it.name == "plcd_t_42" && it.action == TeamAction.REMOVE }) }
    }
}
