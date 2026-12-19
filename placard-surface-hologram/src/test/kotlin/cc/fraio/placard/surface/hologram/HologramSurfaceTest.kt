package cc.fraio.placard.surface.hologram

import cc.fraio.placard.api.action.Action
import cc.fraio.placard.api.action.ActionContext
import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.HologramLocation
import cc.fraio.placard.api.hologram.HologramSource
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.DisplayKind
import cc.fraio.placard.core.packet.EntityPackets
import cc.fraio.placard.core.packet.InteractionSpec
import cc.fraio.placard.core.packet.MetadataEntry
import cc.fraio.placard.core.packet.PacketBackend
import cc.fraio.placard.core.scheduler.ScheduledTask
import cc.fraio.placard.core.scheduler.Scheduler
import cc.fraio.placard.core.storage.HologramStorage
import cc.fraio.placard.core.storage.PlayerSettings
import cc.fraio.placard.core.storage.PlayerStorage
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.logging.Logger

class HologramSurfaceTest {
    @TempDir
    lateinit var tempDir: Path

    private fun testEngine(entities: EntityPackets): PlacardEngine {
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.entities } returns entities
        var nextId = 1000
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

    @Test
    fun `spawns within range, updates metadata only, and destroys past hysteresis`() {
        val entities = mockk<EntityPackets>(relaxed = true)
        val engine = testEngine(entities)
        var playerPos = HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0)
        val surface = HologramSurface(engine) { playerPos }

        engine.holograms.register(
            HologramDefinition(
                id = "welcome",
                source = HologramSource.CONFIG,
                location = HologramLocation("world", 5.0, 64.0, 0.0),
                lines = listOf("<aqua>Hello"),
                viewDistance = 10.0,
            ),
        )

        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)

        surface.tick(viewer)
        verify(exactly = 1) { entities.spawnDisplay(viewer.uuid, any()) }

        playerPos = HologramSurface.ViewerPosition("world", 17.0, 64.0, 0.0)
        surface.tick(viewer)
        verify(exactly = 1) { entities.spawnDisplay(viewer.uuid, any()) }
        verify(exactly = 0) { entities.destroy(viewer.uuid, any()) }

        playerPos = HologramSurface.ViewerPosition("world", 25.0, 64.0, 0.0)
        surface.tick(viewer)
        verify(exactly = 1) { entities.destroy(viewer.uuid, any()) }
    }

    @Test
    fun `spawns interaction entity and dispatches click actions`() {
        val entities = mockk<EntityPackets>(relaxed = true)
        val interactionSlot = slot<InteractionSpec>()
        every { entities.spawnInteraction(any(), capture(interactionSlot)) } returns Unit

        val engine = testEngine(entities)
        val received = mutableListOf<ActionContext>()
        engine.actions.register(object : Action {
            override val id: String = "message"
            override fun execute(viewer: ViewerSession, context: ActionContext) {
                received += context
            }
        })

        val surface = HologramSurface(engine) { HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0) }
        engine.holograms.register(
            HologramDefinition(
                id = "clickable",
                source = HologramSource.API,
                location = HologramLocation("world", 2.0, 64.0, 0.0),
                lines = listOf("<aqua>Click me"),
                viewDistance = 10.0,
                clickActions = listOf("[message] <green>Hello!"),
            ),
        )

        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)
        surface.tick(viewer)

        verify(exactly = 1) { entities.spawnInteraction(viewer.uuid, any()) }
        surface.onInteractEntity(viewer.uuid, interactionSlot.captured.entityId)

        assertEquals(1, received.size)
        assertEquals(ActionContext("hologram", "clickable", "<green>Hello!"), received.single())
    }

    @Test
    fun `cleanupAll destroys all spawned display and interaction entities`() {
        val entities = mockk<EntityPackets>(relaxed = true)
        val engine = testEngine(entities)
        val surface = HologramSurface(engine) { HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0) }
        engine.holograms.register(
            HologramDefinition(
                id = "cleanup-test",
                source = HologramSource.CONFIG,
                location = HologramLocation("world", 2.0, 64.0, 0.0),
                lines = listOf("<aqua>Hello"),
                viewDistance = 10.0,
                clickActions = listOf("[message] hi"),
            ),
        )

        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)
        surface.tick(viewer)
        verify(exactly = 1) { entities.spawnDisplay(viewer.uuid, any()) }
        verify(exactly = 1) { entities.spawnInteraction(viewer.uuid, any()) }

        surface.cleanupAll()
        verify(exactly = 1) { entities.destroy(viewer.uuid, match { it.size == 2 }) }
    }

    @Test
    fun `static and unchanged dynamic holograms send zero redundant metadata updates`() {
        val entities = mockk<EntityPackets>(relaxed = true)
        val engine = testEngine(entities)
        val surface = HologramSurface(engine) { HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0) }
        engine.holograms.register(
            HologramDefinition(
                id = "static-holo",
                source = HologramSource.CONFIG,
                location = HologramLocation("world", 2.0, 64.0, 0.0),
                lines = listOf("<aqua>Static", "<gray>Line 2"),
                viewDistance = 10.0,
            ),
        )
        engine.holograms.register(
            HologramDefinition(
                id = "dynamic-holo",
                source = HologramSource.CONFIG,
                location = HologramLocation("world", 3.0, 64.0, 0.0),
                lines = listOf("<aqua>Player: <ph:player_name>", "<gray>Static 2"),
                viewDistance = 10.0,
            ),
        )

        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)
        surface.tick(viewer)
        surface.tick(viewer)
        surface.tick(viewer)

        verify(exactly = 2) { entities.spawnDisplay(viewer.uuid, any()) }
        verify(exactly = 0) { entities.updateMetadata(viewer.uuid, any(), any()) }
    }

    @Test
    fun `applies visual hover effects with automatic revert and supports ranged click`() {
        val entities = mockk<EntityPackets>(relaxed = true)
        val engine = testEngine(entities)
        val received = mutableListOf<ActionContext>()
        engine.actions.register(object : Action {
            override val id: String = "message"
            override fun execute(viewer: ViewerSession, context: ActionContext) {
                received += context
            }
        })

        var pos = HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0, eyeY = 65.62, dirX = -1.0, dirY = 0.0, dirZ = 0.0)
        val surface = HologramSurface(engine) { pos }
        engine.holograms.register(
            HologramDefinition(
                id = "portal",
                source = HologramSource.CONFIG,
                location = HologramLocation("world", 4.0, 65.5, 0.0),
                lines = listOf("<aqua>Portal"),
                viewDistance = 16.0,
                clickActions = listOf("[message] clicked"),
                clickDistance = 6.0,
                hoverActions = listOf("[message] hovered"),
                hoverLines = listOf("<gold>▶ Click to join!"),
                hoverScale = 1.25f,
                hoverDistance = 5.0,
            ),
        )

        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)

        // Initially looking away: spawns normal hologram, no hover action
        surface.tick(viewer)
        assertEquals(0, received.size)
        verify(exactly = 1) {
            entities.spawnDisplay(
                viewer.uuid,
                match { spec -> spec.metadata.any { it is MetadataEntry.Vector3Val && it.index == 12 && it.x == 1.0f } },
            )
        }

        // Look straight at hologram (distance 4 <= hoverDistance 5): triggers hoverActions once + scales to 1.25f
        pos = HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0, eyeY = 65.62, dirX = 1.0, dirY = 0.0, dirZ = 0.0)
        surface.tick(viewer)
        surface.tick(viewer)
        assertEquals(listOf(ActionContext("hologram", "portal", "hovered")), received)
        verify(exactly = 1) {
            entities.updateMetadata(
                viewer.uuid,
                any(),
                match { list -> list.any { it is MetadataEntry.Vector3Val && it.index == 12 && it.x == 1.25f } },
            )
        }

        // Ranged click while looking at hologram (distance 4 <= clickDistance 6)
        assertEquals(true, surface.handlePlayerClick(viewer.uuid))
        assertEquals(
            listOf(
                ActionContext("hologram", "portal", "hovered"),
                ActionContext("hologram", "portal", "clicked"),
            ),
            received,
        )

        // Look away: automatically reverts scale back to 1.0f
        pos = HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0, eyeY = 65.62, dirX = -1.0, dirY = 0.0, dirZ = 0.0)
        surface.tick(viewer)
        verify(exactly = 1) {
            entities.updateMetadata(
                viewer.uuid,
                any(),
                match { list -> list.any { it is MetadataEntry.Vector3Val && it.index == 12 && it.x == 1.0f } },
            )
        }

        // Out of clickDistance (distance 10 > 6): ranged click returns false
        pos = HologramSurface.ViewerPosition("world", -6.0, 64.0, 0.0, eyeY = 65.62, dirX = 1.0, dirY = 0.0, dirZ = 0.0)
        assertEquals(false, surface.handlePlayerClick(viewer.uuid))
    }

    @Test
    fun `spawns unified text, 3D item, and 3D block displays in one hologram and cleans all up together`() {
        val entities = mockk<EntityPackets>(relaxed = true)
        val engine = testEngine(entities)
        val surface = HologramSurface(engine) { HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0) }
        engine.holograms.register(
            HologramDefinition(
                id = "mixed",
                source = HologramSource.CONFIG,
                location = HologramLocation("world", 3.0, 65.0, 0.0),
                lines = listOf(
                    "[item:diamond_sword scale=0.8 spin=true] <gold>PvP Shop",
                    "[block:emerald_block scale=0.6 spin=false]",
                    "<gray>Right click to open",
                ),
                viewDistance = 16.0,
            ),
        )

        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)
        surface.tick(viewer)

        verify(exactly = 1) { entities.spawnDisplay(viewer.uuid, match { it.kind == DisplayKind.TEXT }) }
        verify(exactly = 1) { entities.spawnDisplay(viewer.uuid, match { it.kind == DisplayKind.ITEM }) }
        verify(exactly = 1) { entities.spawnDisplay(viewer.uuid, match { it.kind == DisplayKind.BLOCK }) }

        // Next tick spins only the spinning item attachment (1 quaternion metadata update)
        engine.incrementTick()
        surface.tick(viewer)
        verify(exactly = 1) {
            entities.updateMetadata(viewer.uuid, any(), match { list -> list.any { it is MetadataEntry.QuaternionVal } })
        }

        // Cleanup destroys all 3 display entities together
        surface.cleanupAll()
        verify(exactly = 1) { entities.destroy(viewer.uuid, match { it.size == 3 }) }
    }

    @Test
    fun `paged hologram tracks pages independently per viewer via next_page and prev_page`() {
        val entities = mockk<EntityPackets>(relaxed = true)
        val engine = testEngine(entities)
        val viewerA = UUID.randomUUID()
        val viewerB = UUID.randomUUID()
        val surface = HologramSurface(engine) {
            HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0, 65.62, 1.0, 0.0, 0.0)
        }
        engine.holograms.register(
            HologramDefinition(
                id = "board",
                source = HologramSource.CONFIG,
                location = HologramLocation("world", 3.0, 65.45, 0.0),
                lines = emptyList(),
                viewDistance = 16.0,
                clickActions = listOf("[next_page]"),
                clickDistance = 10.0,
                pages = listOf(
                    cc.fraio.placard.api.hologram.HologramPage(listOf("Page <ph:holo_page>/<ph:holo_pages>: Kills")),
                    cc.fraio.placard.api.hologram.HologramPage(listOf("Page <ph:holo_page>/<ph:holo_pages>: Money")),
                ),
            ),
        )

        val sessionA = engine.handleViewerJoin(viewerA, "Alex", ViewerCapabilities(773, true, true, true, true, false))
        val sessionB = engine.handleViewerJoin(viewerB, "Steve", ViewerCapabilities(773, true, true, true, true, false))
        surface.onViewerJoin(sessionA)
        surface.onViewerJoin(sessionB)
        surface.tick(sessionA)
        surface.tick(sessionB)

        assertEquals(0, surface.getPage(viewerA, "board"))
        assertEquals(0, surface.getPage(viewerB, "board"))

        // Viewer A clicks -> advances to page 2 while Viewer B stays on page 1
        assertTrue(surface.handlePlayerClick(viewerA))
        assertEquals(1, surface.getPage(viewerA, "board"))
        assertEquals(0, surface.getPage(viewerB, "board"))

        surface.tick(sessionA)
        verify(atLeast = 1) {
            entities.updateMetadata(
                viewerA,
                any(),
                match { list ->
                    list.any { it is MetadataEntry.ComponentVal && it.value.toString().contains("Page 2/2: Money") }
                },
            )
        }
    }

    @Test
    fun `spawnPopup spawns, animates rise-and-shrink on next tick, and destroys on expiry`() {
        val entities = mockk<EntityPackets>(relaxed = true)
        val engine = testEngine(entities)
        val viewerId = UUID.randomUUID()
        val surface = HologramSurface(engine) {
            HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0)
        }
        engine.popupHandler = surface::spawnPopup

        val session = engine.handleViewerJoin(viewerId, "Alex", ViewerCapabilities(773, true, true, true, true, false))
        surface.onViewerJoin(session)

        engine.spawnPopup(
            cc.fraio.placard.api.hologram.PopupSpec(
                location = HologramLocation("world", 1.0, 66.0, 1.0),
                text = "<gold>+250 XP",
                durationTicks = 5,
                riseDistance = 1.2,
            ),
        )
        verify(exactly = 1) { entities.spawnDisplay(viewerId, match { it.kind == DisplayKind.TEXT }) }

        // Next tick triggers smooth client-side interpolation metadata update
        engine.incrementTick()
        surface.tick(session)
        verify(exactly = 1) {
            entities.updateMetadata(
                viewerId,
                any(),
                match { list -> list.any { it is MetadataEntry.Vector3Val && it.index == 11 && it.y == 1.2f } },
            )
        }

        // Advance to expiry tick -> popup is destroyed
        repeat(4) { engine.incrementTick() }
        surface.tick(session)
        verify(exactly = 1) { entities.destroy(viewerId, match { it.size == 1 }) }
    }
}
