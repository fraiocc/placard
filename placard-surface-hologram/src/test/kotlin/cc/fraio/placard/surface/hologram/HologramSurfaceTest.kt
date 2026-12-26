package cc.fraio.placard.surface.hologram

import cc.fraio.placard.api.action.Action
import cc.fraio.placard.api.action.ActionContext
import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.HologramLocation
import cc.fraio.placard.api.hologram.HologramPage
import cc.fraio.placard.api.hologram.HologramSource
import cc.fraio.placard.api.hologram.HologramStyle
import cc.fraio.placard.api.hologram.PopupSpec
import cc.fraio.placard.api.placeholder.PlaceholderProvider
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.DisplayKind
import cc.fraio.placard.core.packet.EntityPackets
import cc.fraio.placard.core.packet.InteractionSpec
import cc.fraio.placard.core.packet.MetadataEntry
import cc.fraio.placard.core.packet.PacketBackend
import cc.fraio.placard.core.packet.PacketListener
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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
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
        engine.placeholders.register(object : PlaceholderProvider {
            override val id: String = "player_name"
            override val affinity: ThreadAffinity = ThreadAffinity.ANY
            override fun resolve(viewer: ViewerSession, args: String) = PlaceholderValue(viewer.name)
        })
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
        engine.placeholders.register(object : PlaceholderProvider {
            override val id: String = "player_name"
            override val affinity: ThreadAffinity = ThreadAffinity.ANY
            override fun resolve(viewer: ViewerSession, args: String) = PlaceholderValue(viewer.name)
        })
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
        engine.placeholders.register(object : PlaceholderProvider {
            override val id: String = "player_name"
            override val affinity: ThreadAffinity = ThreadAffinity.ANY
            override fun resolve(viewer: ViewerSession, args: String) = PlaceholderValue(viewer.name)
        })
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

    @Test
    fun `onInteractEntity enforces distance, world, and surface toggle without burning cooldown on rejection`() {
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

        var pos = HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0)
        val surface = HologramSurface(engine) { pos }
        engine.holograms.register(
            HologramDefinition(
                id = "reach-test",
                source = HologramSource.API,
                location = HologramLocation("world", 2.0, 64.0, 0.0),
                lines = listOf("<aqua>Click"),
                viewDistance = 48.0,
                clickActions = listOf("[message] ok"),
                clickDistance = 4.0,
            ),
        )

        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)
        surface.tick(viewer)
        val interId = interactionSlot.captured.entityId

        // Out of clickDistance (reach exploit attempt) -> blocked, cooldown NOT consumed
        pos = HologramSurface.ViewerPosition("world", 20.0, 64.0, 0.0)
        surface.onInteractEntity(viewer.uuid, interId)
        assertEquals(0, received.size)

        // Different world -> blocked, cooldown NOT consumed
        pos = HologramSurface.ViewerPosition("world_nether", 2.0, 64.0, 0.0)
        surface.onInteractEntity(viewer.uuid, interId)
        assertEquals(0, received.size)

        // Surface toggled off -> blocked, cooldown NOT consumed
        pos = HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0)
        engine.setSurfaceEnabled(viewer.uuid, "hologram", false, persist = false)
        surface.onInteractEntity(viewer.uuid, interId)
        assertEquals(0, received.size)

        // Re-enable surface within clickDistance -> immediately succeeds (proving cooldown was not burned)
        engine.setSurfaceEnabled(viewer.uuid, "hologram", true, persist = false)
        surface.onInteractEntity(viewer.uuid, interId)
        assertEquals(1, received.size)
        assertEquals("ok", received.single().arguments)
    }

    @Test
    fun `empty page does not permanently blank hologram when returning to non-empty page`() {
        val entities = mockk<EntityPackets>(relaxed = true)
        val updates = mutableListOf<List<MetadataEntry>>()
        every { entities.updateMetadata(any(), any(), capture(updates)) } returns Unit

        val engine = testEngine(entities)
        engine.placeholders.register(object : PlaceholderProvider {
            override val id: String = "player_name"
            override val affinity: ThreadAffinity = ThreadAffinity.ANY
            override fun resolve(viewer: ViewerSession, args: String) = PlaceholderValue(viewer.name)
        })
        val surface = HologramSurface(engine) { HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0) }
        engine.holograms.register(
            HologramDefinition(
                id = "paged-empty",
                source = HologramSource.CONFIG,
                location = HologramLocation("world", 3.0, 65.0, 0.0),
                lines = emptyList(),
                viewDistance = 16.0,
                pages = listOf(
                    HologramPage(listOf("<aqua>Welcome <ph:player_name>")),
                    HologramPage(emptyList()),
                ),
            ),
        )

        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)
        surface.tick(viewer)

        // Flip to empty page 2
        surface.setPage(viewer.uuid, "paged-empty", 1)
        surface.tick(viewer)
        assertEquals(1, updates.size)
        val emptyComp = updates.last().filterIsInstance<MetadataEntry.ComponentVal>().single().value
        assertEquals("", net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(emptyComp))

        // Return to page 1 -> must re-render page 1 text, not stay blank
        surface.setPage(viewer.uuid, "paged-empty", 0)
        surface.tick(viewer)
        assertEquals(2, updates.size)
        val restoredComp = updates.last().filterIsInstance<MetadataEntry.ComponentVal>().single().value
        assertTrue(
            net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(restoredComp)
                .contains("Welcome Alex"),
        )
    }

    @Test
    fun `popups expire on world change, survive hologram-free world, enforce cap, and emit interpolation delay 0`() {
        val entities = mockk<EntityPackets>(relaxed = true)
        val updates = mutableListOf<List<MetadataEntry>>()
        every { entities.updateMetadata(any(), any(), capture(updates)) } returns Unit

        val engine = testEngine(entities)
        var pos = HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0)
        val surface = HologramSurface(engine) { pos }
        engine.holograms.register(
            HologramDefinition(
                id = "world-holo",
                source = HologramSource.CONFIG,
                location = HologramLocation("world", 2.0, 65.0, 0.0),
                lines = listOf("<aqua>Hello"),
                viewDistance = 16.0,
            ),
        )

        val viewerId = UUID.randomUUID()
        val session = engine.handleViewerJoin(viewerId, "Alex", ViewerCapabilities(773, true, true, true, true, false))
        surface.onViewerJoin(session)
        surface.tick(session)

        // Spawn popup in "world", animate on tick 1 -> must emit IntVal(8, 0)
        surface.spawnPopup(
            PopupSpec(
                location = HologramLocation("world", 1.0, 66.0, 1.0),
                text = "<gold>+100 XP",
                durationTicks = 20,
            ),
        )
        engine.incrementTick()
        surface.tick(session)
        assertTrue(updates.any { list -> list.any { it is MetadataEntry.IntVal && it.index == 8 && it.value == 0 } })

        // Move to hologram-free "world_nether" -> world popup is destroyed
        pos = HologramSurface.ViewerPosition("world_nether", 0.0, 64.0, 0.0)
        engine.incrementTick()
        surface.tick(session)
        verify(atLeast = 1) { entities.destroy(viewerId, match { it.size == 1 }) }

        // Spawn new popup in hologram-free "world_nether" -> must NOT be falsely destroyed on first tick
        val destroyedBefore = mutableListOf<IntArray>()
        every { entities.destroy(viewerId, capture(destroyedBefore)) } returns Unit
        surface.spawnPopup(
            PopupSpec(
                location = HologramLocation("world_nether", 1.0, 66.0, 1.0),
                text = "<green>Nether popup",
                durationTicks = 20,
            ),
        )
        engine.incrementTick()
        surface.tick(session)
        assertTrue(destroyedBefore.isEmpty())

        // Enforce MAX_POPUPS_PER_VIEWER cap (32): spawning 35 more evicts oldest
        repeat(35) { idx ->
            surface.spawnPopup(
                PopupSpec(
                    location = HologramLocation("world_nether", 1.0, 66.0, 1.0),
                    text = "+$idx",
                    durationTicks = 40,
                ),
            )
        }
        assertEquals(4, destroyedBefore.size)
    }

    @Test
    fun `rayBoxDistance rejects NaN, normalizes direction, and hitDistance handles translated holograms`() {
        // NaN inputs must never return 0.0 hit
        assertEquals(-1.0, HologramSurface.rayBoxDistance(Double.NaN, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0, 10.0))
        assertEquals(-1.0, HologramSurface.rayBoxDistance(0.0, 0.0, 0.0, Double.NaN, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0, 10.0))
        assertEquals(-1.0, HologramSurface.rayBoxDistance(0.0, 0.0, 0.0, 1.0, 0.0, 0.0, Double.NaN, 0.0, 0.0, 1.0, 1.0, 1.0, 10.0))

        // Non-unit direction vector produces exact same distance as unit vector
        val unitDist = HologramSurface.rayBoxDistance(0.0, 0.5, 0.5, 1.0, 0.0, 0.0, 4.0, 0.0, 0.0, 5.0, 1.0, 1.0, 10.0)
        val scaledDist = HologramSurface.rayBoxDistance(0.0, 0.5, 0.5, 5.0, 0.0, 0.0, 4.0, 0.0, 0.0, 5.0, 1.0, 1.0, 10.0)
        assertEquals(4.0, unitDist, 1e-6)
        assertEquals(unitDist, scaledDist, 1e-6)

        // Translated hologram (translationY = 10f) is still hit by ranged click
        val entities = mockk<EntityPackets>(relaxed = true)
        val engine = testEngine(entities)
        val received = mutableListOf<ActionContext>()
        engine.actions.register(object : Action {
            override val id: String = "message"
            override fun execute(viewer: ViewerSession, context: ActionContext) {
                received += context
            }
        })

        // Player at y=74 (eyeY=75.62) looking along +X at hologram anchored at y=65 with translationY=+10.5 (box y=75.5..75.85)
        val pos = HologramSurface.ViewerPosition("world", 0.0, 74.0, 0.0, eyeY = 75.62, dirX = 1.0, dirY = 0.0, dirZ = 0.0)
        val surface = HologramSurface(engine) { pos }
        engine.holograms.register(
            HologramDefinition(
                id = "translated",
                source = HologramSource.CONFIG,
                location = HologramLocation("world", 4.0, 65.0, 0.0),
                lines = listOf("<aqua>High up"),
                viewDistance = 20.0,
                style = HologramStyle(translationY = 10.5f),
                clickActions = listOf("[message] hit"),
                clickDistance = 6.0,
            ),
        )
        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)
        surface.tick(viewer)

        assertTrue(surface.handlePlayerClick(viewer.uuid))
        assertEquals(1, received.size)
        assertEquals("hit", received.single().arguments)
    }

    @Test
    fun `hoverActions supports built-in next_page action`() {
        val entities = mockk<EntityPackets>(relaxed = true)
        val engine = testEngine(entities)
        var pos = HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0, eyeY = 65.62, dirX = -1.0, dirY = 0.0, dirZ = 0.0)
        val surface = HologramSurface(engine) { pos }
        engine.holograms.register(
            HologramDefinition(
                id = "hover-paged",
                source = HologramSource.CONFIG,
                location = HologramLocation("world", 3.0, 65.45, 0.0),
                lines = emptyList(),
                viewDistance = 16.0,
                hoverActions = listOf("[next_page]"),
                hoverDistance = 6.0,
                pages = listOf(
                    HologramPage(listOf("Page 1")),
                    HologramPage(listOf("Page 2")),
                ),
            ),
        )
        val viewer = engine.handleViewerJoin(
            UUID.randomUUID(),
            "Alex",
            ViewerCapabilities(773, true, true, true, true, false),
        )
        surface.onViewerJoin(viewer)
        surface.tick(viewer)
        assertEquals(0, surface.getPage(viewer.uuid, "hover-paged"))

        pos = HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0, eyeY = 65.62, dirX = 1.0, dirY = 0.0, dirZ = 0.0)
        surface.tick(viewer)
        assertEquals(1, surface.getPage(viewer.uuid, "hover-paged"))
    }

    @Test
    fun `HologramModule disable unregisters popupHandler, packetListener, and surface before cleanupAll`() {
        val order = mutableListOf<String>()
        val entities = mockk<EntityPackets>(relaxed = true)
        val backend = mockk<PacketBackend>(relaxed = true)
        every { backend.entities } returns entities
        var nextId = 2000
        every { backend.nextEntityId() } answers { nextId++ }
        every { backend.unregisterListener(any<PacketListener>()) } answers {
            order += "unregisterListener"
        }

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

        val module = HologramModule { HologramSurface.ViewerPosition("world", 0.0, 64.0, 0.0) }
        engine.modules.register(module)
        engine.modules.enableModule(module)
        val surface = engine.surface("hologram") as HologramSurface
        assertTrue(engine.popupHandler != null)
        engine.holograms.register(
            HologramDefinition(
                id = "mod-holo",
                source = HologramSource.CONFIG,
                location = HologramLocation("world", 2.0, 64.0, 0.0),
                lines = listOf("<aqua>Module"),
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

        every { entities.destroy(any(), any()) } answers {
            assertNull(engine.popupHandler)
            assertNull(engine.surface("hologram"))
            order += "destroy"
        }

        module.disable()

        assertNull(engine.popupHandler)
        assertNull(engine.surface("hologram"))
        assertEquals(listOf("unregisterListener", "destroy"), order)
        assertFalse(surface.handlePlayerClick(viewer.uuid))
    }
}
