package cc.fraio.placard.surface.nametag

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.module.ModuleContext
import cc.fraio.placard.api.placeholder.PlaceholderProvider
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.AttributePackets
import cc.fraio.placard.core.packet.DisplayEntitySpec
import cc.fraio.placard.core.packet.EntityPackets
import cc.fraio.placard.core.packet.MetadataEntry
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
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.logging.Logger

class NametagSurfaceTest {
    @TempDir
    lateinit var tempDir: Path

    private class DeferredScheduler : Scheduler {
        private val queue = ArrayDeque<() -> Unit>()

        override fun runPlayer(uuid: UUID, task: () -> Unit) {
            queue.addLast(task)
        }

        override fun runGlobal(task: () -> Unit) {
            queue.addLast(task)
        }

        override fun runAt(world: String, x: Double, y: Double, z: Double, task: () -> Unit) {
            queue.addLast(task)
        }

        override fun runAsync(task: () -> Unit) {
            queue.addLast(task)
        }

        override fun runPlayerTimer(uuid: UUID, delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask =
            mockk(relaxed = true)

        override fun runGlobalTimer(delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask =
            mockk(relaxed = true)

        fun flush() {
            while (queue.isNotEmpty()) {
                queue.removeFirst().invoke()
            }
        }
    }

    private data class TestHarness(
        val engine: PlacardEngine,
        val backend: PacketBackend,
        val entities: EntityPackets,
        val scoreboard: ScoreboardPackets,
        val attributes: AttributePackets,
        val deferred: DeferredScheduler?,
    )

    private fun createHarness(startEntityId: Int = 5001, deferTasks: Boolean = false): TestHarness {
        val entities = mockk<EntityPackets>(relaxed = true)
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val attributes = mockk<AttributePackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.entities } returns entities
        every { backend.scoreboard } returns scoreboard
        every { backend.attributes } returns attributes
        var nextId = startEntityId
        every { backend.nextEntityId() } answers { nextId++ }

        val deferred = if (deferTasks) DeferredScheduler() else null
        val scheduler: Scheduler = deferred ?: object : Scheduler {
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
        return TestHarness(engine, backend, entities, scoreboard, attributes, deferred)
    }

    @Test
    fun `merges passengers and sends name_tag_distance on 26_2+ clients`() {
        val harness = createHarness(5001)
        val engine = harness.engine

        val targetUuid = UUID.randomUUID()
        val targetState = TargetPlayerState(42, targetUuid, "Steve", 0.0, 64.0, 0.0, false, false, false)
        val surface = NametagSurface(engine) { if (it == targetUuid) targetState else null }

        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(775, true, true, true, true, supportsNameTagDistanceAttribute = true),
        )
        viewer.activeProfile = SimpleProfile("default", 0, { true }, mapOf("nametag" to NametagConfig()))
        surface.onViewerJoin(viewer)
        surface.onEntitySpawn(viewer.uuid, 42, targetUuid)
        surface.tick(viewer)

        verify(exactly = 1) { harness.attributes.sendEntityAttribute(viewer.uuid, 42, "minecraft:name_tag_distance", 0.0) }
        verify(exactly = 1) { harness.entities.setPassengers(viewer.uuid, 42, match { it.contentEquals(intArrayOf(5001)) }) }

        surface.onPassengersSet(viewer.uuid, 42, intArrayOf(99))
        verify(exactly = 1) { harness.entities.setPassengers(viewer.uuid, 42, match { it.contentEquals(intArrayOf(99, 5001)) }) }

        surface.onEntitiesDestroy(viewer.uuid, intArrayOf(42))
        verify(exactly = 1) { harness.entities.destroy(viewer.uuid, match { it.contentEquals(intArrayOf(5001)) }) }
        verify(exactly = 1) { harness.scoreboard.sendTeam(viewer.uuid, match { it.name == "plcd_h_2a" && it.action == TeamAction.REMOVE }) }
    }

    @Test
    fun `cleans up teams and attributes when switching between DISPLAY and TEAM modes`() {
        val harness = createHarness(6001)
        val engine = harness.engine

        val targetUuid = UUID.randomUUID()
        val targetState = TargetPlayerState(42, targetUuid, "Steve", 0.0, 64.0, 0.0, false, false, false, "world")
        val surface = NametagSurface(engine) { if (it == targetUuid) targetState else null }

        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(775, true, true, true, true, supportsNameTagDistanceAttribute = true),
        )
        viewer.activeProfile = SimpleProfile("default", 0, { true }, mapOf("nametag" to NametagConfig()))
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

        verify(exactly = 1) { harness.scoreboard.sendTeam(viewer.uuid, match { it.name == "plcd_h_2a" && it.action == TeamAction.REMOVE }) }
        verify(exactly = 1) { harness.attributes.sendEntityAttribute(viewer.uuid, 42, "minecraft:name_tag_distance", 64.0) }
        verify(exactly = 1) { harness.scoreboard.sendTeam(viewer.uuid, match { it.name == "plcd_t_2a" && it.action == TeamAction.CREATE }) }

        viewer.activeProfile = SimpleProfile(
            "display",
            2,
            { true },
            mapOf("nametag" to NametagConfig(mode = NametagMode.DISPLAY)),
        )
        surface.tick(viewer)

        verify(exactly = 1) { harness.scoreboard.sendTeam(viewer.uuid, match { it.name == "plcd_t_2a" && it.action == TeamAction.REMOVE }) }
    }

    @Test
    fun `same-tick spawn followed by passengers and destroy preserves ordering with deferred scheduler`() {
        val harness = createHarness(5101, deferTasks = true)
        val engine = harness.engine
        val deferred = harness.deferred!!

        val targetA = UUID.randomUUID()
        val targetB = UUID.randomUUID()
        val states = mapOf(
            targetA to TargetPlayerState(42, targetA, "Steve", 0.0, 64.0, 0.0, false, false, false, "world"),
            targetB to TargetPlayerState(43, targetB, "Bob", 1.0, 64.0, 0.0, false, false, false, "world"),
        )
        val surface = NametagSurface(engine) { states[it] }

        val viewer = engine.handleViewerJoin(UUID.randomUUID(), "Alex", ViewerCapabilities(775, true, true, true, true, false))
        deferred.flush()
        viewer.activeProfile = SimpleProfile("default", 0, { true }, mapOf("nametag" to NametagConfig()))
        surface.onViewerJoin(viewer)

        // Same-tick Netty burst BEFORE runPlayer executes
        surface.onEntitySpawn(viewer.uuid, 42, targetA)
        surface.onPassengersSet(viewer.uuid, 42, intArrayOf(99))
        surface.onEntitySpawn(viewer.uuid, 43, targetB)
        surface.onEntitiesDestroy(viewer.uuid, intArrayOf(43))

        deferred.flush()
        engine.incrementTick()
        surface.tick(viewer)

        verify(exactly = 1) { harness.entities.spawnDisplay(viewer.uuid, any()) }
        verify(exactly = 1) { harness.entities.setPassengers(viewer.uuid, 42, match { it.contentEquals(intArrayOf(99, 5101)) }) }
        verify(exactly = 0) { harness.scoreboard.sendTeam(viewer.uuid, match { it.name == "plcd_h_2b" }) }
    }

    @Test
    fun `destroyTag does not send setPassengers when hiding display on invisibility`() {
        val harness = createHarness(5201)
        val engine = harness.engine

        val targetUuid = UUID.randomUUID()
        var targetState = TargetPlayerState(42, targetUuid, "Steve", 0.0, 64.0, 0.0, false, false, false, "world")
        val surface = NametagSurface(engine) { if (it == targetUuid) targetState else null }

        val viewer = engine.handleViewerJoin(UUID.randomUUID(), "Alex", ViewerCapabilities(775, true, true, true, true, false))
        viewer.activeProfile = SimpleProfile("default", 0, { true }, mapOf("nametag" to NametagConfig()))
        surface.onViewerJoin(viewer)
        surface.onEntitySpawn(viewer.uuid, 42, targetUuid)
        engine.incrementTick()
        surface.tick(viewer)
        surface.onPassengersSet(viewer.uuid, 42, intArrayOf(99))

        targetState = targetState.copy(invisible = true)
        engine.incrementTick()
        surface.tick(viewer)

        verify(exactly = 1) { harness.entities.destroy(viewer.uuid, match { it.contentEquals(intArrayOf(5201)) }) }
        // Only the initial attach ([5201]) and passenger merge ([99, 5201]); destroyTag must NOT send setPassengers.
        verify(exactly = 2) { harness.entities.setPassengers(viewer.uuid, 42, any()) }
    }

    @Test
    fun `sneak and invisibility behave properly in DISPLAY and TEAM modes with delta metadata`() {
        val harness = createHarness(5301)
        val engine = harness.engine

        val targetUuid = UUID.randomUUID()
        var targetState = TargetPlayerState(42, targetUuid, "Steve", 0.0, 64.0, 0.0, false, false, false, "world")
        val surface = NametagSurface(engine) { if (it == targetUuid) targetState else null }

        val viewer = engine.handleViewerJoin(UUID.randomUUID(), "Alex", ViewerCapabilities(775, true, true, true, true, false))
        viewer.activeProfile = SimpleProfile("display", 0, { true }, mapOf("nametag" to NametagConfig(hideWhenSneaking = false)))
        surface.onViewerJoin(viewer)
        surface.onEntitySpawn(viewer.uuid, 42, targetUuid)
        engine.incrementTick()
        surface.tick(viewer)

        // Sneak with hideWhenSneaking = false -> sends 2-entry delta metadata (opacity 26 + flags 27)
        targetState = targetState.copy(sneaking = true)
        engine.incrementTick()
        surface.tick(viewer)

        val metaSlot = slot<List<MetadataEntry>>()
        verify(exactly = 1) { harness.entities.updateMetadata(viewer.uuid, 5301, capture(metaSlot)) }
        assertEquals(2, metaSlot.captured.size)
        assertTrue(metaSlot.captured.any { it == MetadataEntry.ByteVal(26, 100) })
        assertTrue(metaSlot.captured.any { it == MetadataEntry.ByteVal(27, 0x00) })

        // Switch to hideWhenSneaking = true while sneaking -> destroys display
        viewer.activeProfile = SimpleProfile("display-hide", 0, { true }, mapOf("nametag" to NametagConfig(hideWhenSneaking = true)))
        engine.incrementTick()
        surface.tick(viewer)
        verify(exactly = 1) { harness.entities.destroy(viewer.uuid, match { it.contentEquals(intArrayOf(5301)) }) }

        // TEAM mode: visible creates display team, invisible removes display team and hides vanilla tag
        targetState = targetState.copy(sneaking = false, invisible = false)
        viewer.activeProfile = SimpleProfile("team", 1, { true }, mapOf("nametag" to NametagConfig(mode = NametagMode.TEAM, prefix = "[T] ")))
        engine.incrementTick()
        surface.tick(viewer)
        verify(exactly = 1) { harness.scoreboard.sendTeam(viewer.uuid, match { it.name == "plcd_t_2a" && it.action == TeamAction.CREATE }) }

        targetState = targetState.copy(invisible = true)
        engine.incrementTick()
        surface.tick(viewer)
        verify(exactly = 1) { harness.scoreboard.sendTeam(viewer.uuid, match { it.name == "plcd_t_2a" && it.action == TeamAction.REMOVE }) }
        verify(atLeast = 2) { harness.scoreboard.sendTeam(viewer.uuid, match { it.name == "plcd_h_2a" && it.action == TeamAction.CREATE }) }
    }

    @Test
    fun `world change clears tracked targets even when target moves to same new world`() {
        val harness = createHarness(5401)
        val engine = harness.engine

        val viewerUuid = UUID.randomUUID()
        val targetUuid = UUID.randomUUID()
        var currentWorld = "world_a"
        val surface = NametagSurface(engine) { uuid ->
            when (uuid) {
                viewerUuid -> TargetPlayerState(1, viewerUuid, "Alex", 0.0, 64.0, 0.0, false, false, false, currentWorld)
                targetUuid -> TargetPlayerState(42, targetUuid, "Steve", 0.0, 64.0, 0.0, false, false, false, currentWorld)
                else -> null
            }
        }

        val viewer = engine.handleViewerJoin(viewerUuid, "Alex", ViewerCapabilities(775, true, true, true, true, false))
        viewer.activeProfile = SimpleProfile("default", 0, { true }, mapOf("nametag" to NametagConfig()))
        surface.onViewerJoin(viewer)
        surface.onEntitySpawn(viewer.uuid, 42, targetUuid)
        engine.incrementTick()
        surface.tick(viewer)
        verify(exactly = 1) { harness.entities.spawnDisplay(viewer.uuid, any()) }

        // Both warp to world_b out of view range (no DESTROY_ENTITIES)
        currentWorld = "world_b"
        engine.incrementTick()
        surface.tick(viewer)

        verify(exactly = 1) { harness.scoreboard.sendTeam(viewer.uuid, match { it.name == "plcd_h_2a" && it.action == TeamAction.REMOVE }) }
        verify(exactly = 1) { harness.entities.spawnDisplay(viewer.uuid, any()) }
    }

    @Test
    fun `handles entityId reuse, mismatched target entityId, and same-target respawn`() {
        val harness = createHarness(5501)
        val engine = harness.engine

        val steveUuid = UUID.randomUUID()
        val bobUuid = UUID.randomUUID()
        val states = mutableMapOf(
            steveUuid to TargetPlayerState(42, steveUuid, "Steve", 0.0, 64.0, 0.0, false, false, false, "world"),
            bobUuid to TargetPlayerState(42, bobUuid, "Bob", 0.0, 64.0, 0.0, false, false, false, "world"),
        )
        val surface = NametagSurface(engine) { states[it] }

        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(775, true, true, true, true, supportsNameTagDistanceAttribute = true),
        )
        viewer.activeProfile = SimpleProfile("default", 0, { true }, mapOf("nametag" to NametagConfig()))
        surface.onViewerJoin(viewer)

        // 1) Initial spawn + passenger + same-target respawn (B6)
        surface.onEntitySpawn(viewer.uuid, 42, steveUuid)
        engine.incrementTick()
        surface.tick(viewer)
        surface.onPassengersSet(viewer.uuid, 42, intArrayOf(99))
        verify(exactly = 1) { harness.attributes.sendEntityAttribute(viewer.uuid, 42, "minecraft:name_tag_distance", 0.0) }

        surface.onEntitySpawn(viewer.uuid, 42, steveUuid)
        engine.incrementTick()
        surface.tick(viewer)
        verify(exactly = 2) { harness.attributes.sendEntityAttribute(viewer.uuid, 42, "minecraft:name_tag_distance", 0.0) }
        // Stale passenger 99 must NOT be re-attached on respawned entity
        verify(exactly = 1) { harness.entities.setPassengers(viewer.uuid, 42, match { it.contentEquals(intArrayOf(5502)) }) }

        // 2) Entity ID 42 reused for Bob
        surface.onEntitySpawn(viewer.uuid, 42, bobUuid)
        engine.incrementTick()
        surface.tick(viewer)
        verify(exactly = 1) { harness.entities.destroy(viewer.uuid, match { it.contentEquals(intArrayOf(5502)) }) }
        verify(exactly = 1) { harness.entities.setPassengers(viewer.uuid, 42, match { it.contentEquals(intArrayOf(5503)) }) }

        // 3) Target lookup now has newer entityId (99) than tracked entry (42) -> prunes stale entry (B5)
        states[bobUuid] = states[bobUuid]!!.copy(entityId = 99)
        engine.incrementTick()
        surface.tick(viewer)
        verify(exactly = 1) { harness.entities.destroy(viewer.uuid, match { it.contentEquals(intArrayOf(5503)) }) }
    }

    @Test
    fun `isolates multi-profile and mixed-capability renders in shared cache`() {
        val harness = createHarness(5601)
        val engine = harness.engine
        engine.placeholders.register(object : PlaceholderProvider {
            override val id: String = "player_name"
            override val affinity: ThreadAffinity = ThreadAffinity.ANY
            override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue =
                PlaceholderValue(viewer.name)
        })

        val targetUuid = UUID.randomUUID()
        engine.handleViewerJoin(targetUuid, "Steve", ViewerCapabilities(775, true, true, true, true, false))
        val targetState = TargetPlayerState(42, targetUuid, "Steve", 0.0, 64.0, 0.0, false, false, false, "world")
        val surface = NametagSurface(engine) { if (it == targetUuid) targetState else null }

        val viewerA = engine.handleViewerJoin(UUID.randomUUID(), "Alex", ViewerCapabilities(775, true, true, true, true, false))
        val viewerB = engine.handleViewerJoin(UUID.randomUUID(), "Sam", ViewerCapabilities(772, true, true, true, false, false))

        viewerA.activeProfile = SimpleProfile("p1", 0, { true }, mapOf("nametag" to NametagConfig(lines = listOf("P1 <ph:player_name>"))))
        viewerB.activeProfile = SimpleProfile("p2", 0, { true }, mapOf("nametag" to NametagConfig(lines = listOf("P2 <ph:player_name>"))))

        surface.onViewerJoin(viewerA)
        surface.onViewerJoin(viewerB)
        surface.onEntitySpawn(viewerA.uuid, 42, targetUuid)
        surface.onEntitySpawn(viewerB.uuid, 42, targetUuid)

        engine.incrementTick()
        surface.tick(viewerA)
        surface.tick(viewerB)

        val specA = slot<DisplayEntitySpec>()
        val specB = slot<DisplayEntitySpec>()
        verify(exactly = 1) { harness.entities.spawnDisplay(viewerA.uuid, capture(specA)) }
        verify(exactly = 1) { harness.entities.spawnDisplay(viewerB.uuid, capture(specB)) }

        val plain = PlainTextComponentSerializer.plainText()
        val textA = (specA.captured.metadata.first { it.index == 23 } as MetadataEntry.ComponentVal).value
        val textB = (specB.captured.metadata.first { it.index == 23 } as MetadataEntry.ComponentVal).value
        assertEquals("P1 Steve", plain.serialize(textA))
        assertEquals("P2 Steve", plain.serialize(textB))
    }

    @Test
    fun `NametagModule disable unregisters listener and surface before cleanupAll`() {
        val harness = createHarness(5701)
        val engine = harness.engine

        val targetUuid = UUID.randomUUID()
        val targetState = TargetPlayerState(42, targetUuid, "Steve", 0.0, 64.0, 0.0, false, false, false, "world")
        val module = NametagModule { if (it == targetUuid) targetState else null }

        var registeredSurface: Surface? = null
        val context = mockk<ModuleContext>(relaxed = true)
        every { context.placard } returns engine
        every { context.registerSurface(any()) } answers {
            val s = firstArg<Surface>()
            registeredSurface = s
        }

        module.enable(context)
        val surface = registeredSurface as NametagSurface
        val viewer = engine.handleViewerJoin(UUID.randomUUID(), "Alex", ViewerCapabilities(775, true, true, true, true, false))
        viewer.activeProfile = SimpleProfile("default", 0, { true }, mapOf("nametag" to NametagConfig()))
        surface.onViewerJoin(viewer)
        surface.onEntitySpawn(viewer.uuid, 42, targetUuid)
        engine.incrementTick()
        surface.tick(viewer)

        module.disable()

        assertNull(engine.surface("nametag"))
        verifyOrder {
            harness.backend.unregisterListener(surface)
            harness.entities.destroy(viewer.uuid, match { it.contentEquals(intArrayOf(5701)) })
        }
    }
}
