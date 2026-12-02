package cc.fraio.placard.surface.belowname

import cc.fraio.placard.api.condition.Condition
import cc.fraio.placard.api.placeholder.PlaceholderProvider
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.*
import cc.fraio.placard.core.profile.SimpleProfile
import cc.fraio.placard.core.scheduler.ScheduledTask
import cc.fraio.placard.core.scheduler.Scheduler
import cc.fraio.placard.core.storage.HologramStorage
import cc.fraio.placard.core.storage.PlayerSettings
import cc.fraio.placard.core.storage.PlayerStorage
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.logging.Logger

class BelownameSurfaceTest {
    @TempDir
    lateinit var tempDir: Path

    private fun newEngine(scoreboard: ScoreboardPackets): PlacardEngine {
        val backend = object : PacketBackend {
            override val entities: EntityPackets = mockk(relaxed = true)
            override val scoreboard: ScoreboardPackets = scoreboard
            override val tab: TabPackets = mockk(relaxed = true)
            override val attributes: AttributePackets = mockk(relaxed = true)
            override val bossbars: BossBarPackets = mockk(relaxed = true)
            override fun nextEntityId(): Int = 1
            override fun registerListener(listener: PacketListener) {}
            override fun unregisterListener(listener: PacketListener) {}
        }
        val scheduler = object : Scheduler {
            private val noop = object : ScheduledTask {
                override val isCancelled: Boolean = false
                override fun cancel() {}
            }
            override fun runAsync(task: () -> Unit) = task()
            override fun runGlobal(task: () -> Unit) = task()
            override fun runGlobalTimer(delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask = noop
            override fun runPlayer(uuid: UUID, task: () -> Unit) = task()
            override fun runPlayerTimer(uuid: UUID, delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask = noop
            override fun runAt(world: String, x: Double, y: Double, z: Double, task: () -> Unit) = task()
        }
        val storage = object : PlayerStorage {
            override fun load(uuid: UUID) = CompletableFuture.completedFuture(PlayerSettings(uuid))
            override fun save(settings: PlayerSettings) = CompletableFuture.completedFuture<Void>(null)
            override fun saveSync(settings: PlayerSettings) {}
            override fun close() {}
        }
        val holoStorage = object : HologramStorage {
            override fun loadAll() = CompletableFuture.completedFuture(emptyList<cc.fraio.placard.api.hologram.HologramDefinition>())
            override fun save(definition: cc.fraio.placard.api.hologram.HologramDefinition) = CompletableFuture.completedFuture<Void>(null)
            override fun delete(id: String) = CompletableFuture.completedFuture(true)
        }
        return PlacardEngine(
            dataDir = tempDir,
            logger = Logger.getLogger("test"),
            scheduler = scheduler,
            packetBackend = backend,
            playerStorage = storage,
            hologramStorage = holoStorage,
            skinLookupBackend = null,
            permissionChecker = { _, _ -> true },
            worldResolver = { "world" },
        )
    }

    @Test
    fun `creates objective on slot 2, diffs scores, and resets offline targets`() {
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val engine = newEngine(scoreboard)
        val healths = mutableMapOf("Alice" to 20, "Bob" to 15)
        engine.placeholders.register(object : PlaceholderProvider {
            override val id = "health"
            override val affinity = ThreadAffinity.ANY
            override fun resolve(viewer: ViewerSession, args: String) = PlaceholderValue((healths[viewer.name] ?: 0).toString())
        })

        val surface = BelownameSurface(engine)
        val profile = SimpleProfile(
            id = "default",
            priority = 0,
            condition = Condition { true },
            surfaces = mapOf("belowname" to BelownameConfig(number = "<ph:health>", text = "<red>HP</red>")),
        )
        engine.profiles.replaceAll(listOf(profile))

        val caps = ViewerCapabilities(769, true, true, true, true, true)
        val alice = engine.handleViewerJoin(UUID.randomUUID(), "Alice", caps)
        val bob = engine.handleViewerJoin(UUID.randomUUID(), "Bob", caps)
        surface.onViewerJoin(alice)
        surface.onViewerJoin(bob)

        engine.incrementTick()
        surface.tick(alice)

        verify(exactly = 1) { scoreboard.sendObjective(alice.uuid, match { it.action == ObjectiveAction.CREATE && it.name == "placard_bn" }) }
        verify(exactly = 1) { scoreboard.displayObjective(alice.uuid, "placard_bn", 2) }
        verify(exactly = 1) { scoreboard.sendScore(alice.uuid, match { it.entry == "Alice" && it.score == 20 }) }
        verify(exactly = 1) { scoreboard.sendScore(alice.uuid, match { it.entry == "Bob" && it.score == 15 }) }

        // Unchanged tick sends zero packets
        engine.incrementTick()
        surface.tick(alice)
        verify(exactly = 1) { scoreboard.sendScore(alice.uuid, match { it.entry == "Bob" && it.score == 15 }) }

        // Only Bob's health changes -> only Bob updates
        healths["Bob"] = 12
        engine.incrementTick()
        surface.tick(alice)
        verify(exactly = 1) { scoreboard.sendScore(alice.uuid, match { it.entry == "Bob" && it.score == 12 }) }
        verify(exactly = 1) { scoreboard.sendScore(alice.uuid, match { it.entry == "Alice" }) }

        // Bob quits -> resetScore sent for Bob
        engine.handleViewerQuit(bob.uuid)
        surface.onViewerQuit(bob)
        engine.incrementTick()
        surface.tick(alice)
        verify(exactly = 1) { scoreboard.resetScore(alice.uuid, "placard_bn", "Bob") }
    }

    @Test
    fun `resyncs display slot 2 on external conflict and removes when disabled`() {
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val engine = newEngine(scoreboard)
        val surface = BelownameSurface(engine)
        val profile = SimpleProfile(
            id = "default",
            priority = 0,
            condition = Condition { true },
            surfaces = mapOf("belowname" to BelownameConfig(number = "10", text = "<gold>pts</gold>", numberFormat = "fixed:<gold>10 pts</gold>")),
        )
        engine.profiles.replaceAll(listOf(profile))

        val caps = ViewerCapabilities(769, true, true, true, true, true)
        val viewer = engine.handleViewerJoin(UUID.randomUUID(), "Alex", caps)
        surface.onViewerJoin(viewer)

        engine.incrementTick()
        surface.tick(viewer)
        verify(exactly = 1) { scoreboard.displayObjective(viewer.uuid, "placard_bn", 2) }
        verify(exactly = 1) { scoreboard.sendScore(viewer.uuid, match { it.numberFormat is ScoreNumberFormat.Fixed }) }

        surface.onExternalBelowNameConflict(viewer.uuid, "other_plugin")
        engine.incrementTick()
        surface.tick(viewer)
        verify(exactly = 2) { scoreboard.displayObjective(viewer.uuid, "placard_bn", 2) }

        viewer.setSurfaceEnabled("belowname", false)
        engine.incrementTick()
        surface.tick(viewer)
        verify(exactly = 1) { scoreboard.sendObjective(viewer.uuid, match { it.action == ObjectiveAction.REMOVE && it.name == "placard_bn" }) }
    }

    @Test
    fun `parses belowname config including fancy-display and enabled flag`() {
        val engine = newEngine(mockk(relaxed = true))
        val yaml = """
            enabled: true
            number: "<ph:ping>"
            text: "<gray>ms</gray>"
            fancy-display: "<green><ph:ping>ms</green>"
        """.trimIndent()
        val node = YamlConfigurationLoader.builder().source { yaml.reader().buffered() }.build().load()
        val parsed = BelownameConfig.parse(node, engine.conditions)
        assertNotNull(parsed)
        assertEquals("<ph:ping>", parsed!!.number)
        assertEquals("<gray>ms</gray>", parsed.text)
        assertEquals("fixed:<green><ph:ping>ms</green>", parsed.numberFormat)

        val disabledYaml = "enabled: false\nnumber: \"<ph:health>\""
        val disabledNode = YamlConfigurationLoader.builder().source { disabledYaml.reader().buffered() }.build().load()
        assertNull(BelownameConfig.parse(disabledNode, engine.conditions))
    }
}
