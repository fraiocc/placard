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
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.logging.Logger

class BelownameSurfaceTest {
    @TempDir
    lateinit var tempDir: Path

    private fun newEngine(
        scoreboard: ScoreboardPackets,
        onUnregisterListener: (PacketListener) -> Unit = {},
    ): PlacardEngine {
        val backend = object : PacketBackend {
            override val entities: EntityPackets = mockk(relaxed = true)
            override val scoreboard: ScoreboardPackets = scoreboard
            override val tab: TabPackets = mockk(relaxed = true)
            override val attributes: AttributePackets = mockk(relaxed = true)
            override val bossbars: BossBarPackets = mockk(relaxed = true)
            override fun nextEntityId(): Int = 1
            override fun registerListener(listener: PacketListener) {}
            override fun unregisterListener(listener: PacketListener) = onUnregisterListener(listener)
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

        engine.incrementTick()
        surface.tick(alice)
        verify(exactly = 1) { scoreboard.sendScore(alice.uuid, match { it.entry == "Bob" && it.score == 15 }) }

        healths["Bob"] = 12
        engine.incrementTick()
        surface.tick(alice)
        verify(exactly = 1) { scoreboard.sendScore(alice.uuid, match { it.entry == "Bob" && it.score == 12 }) }
        verify(exactly = 1) { scoreboard.sendScore(alice.uuid, match { it.entry == "Alice" }) }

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

    @Test
    fun `fancy-display sends empty objective title on 1_20_3 plus and config text on legacy`() {
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val engine = newEngine(scoreboard)
        val surface = BelownameSurface(engine)
        val profile = SimpleProfile(
            id = "default",
            priority = 0,
            condition = Condition { true },
            surfaces = mapOf(
                "belowname" to BelownameConfig(
                    number = "20",
                    text = "<red>HP</red>",
                    numberFormat = "fixed:<red>20 HP</red>",
                ),
            ),
        )
        engine.profiles.replaceAll(listOf(profile))

        val modernCaps = ViewerCapabilities(769, true, true, true, true, true)
        val legacyCaps = ViewerCapabilities(763, false, false, false, false, false)
        val modern = engine.handleViewerJoin(UUID.randomUUID(), "Modern", modernCaps)
        val legacy = engine.handleViewerJoin(UUID.randomUUID(), "Legacy", legacyCaps)
        surface.onViewerJoin(modern)
        surface.onViewerJoin(legacy)

        engine.incrementTick()
        surface.tick(modern)
        surface.tick(legacy)

        verify(exactly = 1) {
            scoreboard.sendObjective(
                modern.uuid,
                match {
                    it.action == ObjectiveAction.CREATE &&
                        it.name == "placard_bn" &&
                        it.displayName == Component.empty()
                },
            )
        }
        verify(exactly = 1) {
            scoreboard.sendScore(
                modern.uuid,
                match { it.entry == "Modern" && it.numberFormat is ScoreNumberFormat.Fixed },
            )
        }

        val expectedLegacyTitle = Component.text("HP", NamedTextColor.RED)
        verify(exactly = 1) {
            scoreboard.sendObjective(
                legacy.uuid,
                match {
                    it.action == ObjectiveAction.CREATE &&
                        it.name == "placard_bn" &&
                        it.displayName == expectedLegacyTitle
                },
            )
        }
        verify(exactly = 1) {
            scoreboard.sendScore(
                legacy.uuid,
                match { it.entry == "Legacy" && it.numberFormat == ScoreNumberFormat.Default },
            )
        }
    }

    @Test
    fun `onExternalBelowNameConflict resyncs lock-free and ignores own objective`() {
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val engine = newEngine(scoreboard)
        val surface = BelownameSurface(engine)
        val profile = SimpleProfile(
            id = "default",
            priority = 0,
            condition = Condition { true },
            surfaces = mapOf("belowname" to BelownameConfig(number = "10", text = "<red>HP</red>")),
        )
        engine.profiles.replaceAll(listOf(profile))

        val caps = ViewerCapabilities(769, true, true, true, true, true)
        val viewer = engine.handleViewerJoin(UUID.randomUUID(), "Sam", caps)
        surface.onViewerJoin(viewer)

        engine.incrementTick()
        surface.tick(viewer)
        verify(exactly = 1) { scoreboard.displayObjective(viewer.uuid, "placard_bn", 2) }

        surface.onExternalBelowNameConflict(viewer.uuid, "placard_bn")
        engine.incrementTick()
        surface.tick(viewer)
        verify(exactly = 1) { scoreboard.displayObjective(viewer.uuid, "placard_bn", 2) }

        surface.onExternalBelowNameConflict(viewer.uuid, "other_plugin")
        assertTrue(viewer.consumeDirty("belowname"))
        engine.incrementTick()
        surface.tick(viewer)
        verify(exactly = 2) { scoreboard.displayObjective(viewer.uuid, "placard_bn", 2) }
    }

    @Test
    fun `cleanupAll sends remove objective even when viewer is missing from engine`() {
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val engine = newEngine(scoreboard)
        val surface = BelownameSurface(engine)
        val profile = SimpleProfile(
            id = "default",
            priority = 0,
            condition = Condition { true },
            surfaces = mapOf("belowname" to BelownameConfig(number = "10", text = "<red>HP</red>")),
        )
        engine.profiles.replaceAll(listOf(profile))

        val caps = ViewerCapabilities(769, true, true, true, true, true)
        val viewer = engine.handleViewerJoin(UUID.randomUUID(), "Ghost", caps)
        surface.onViewerJoin(viewer)

        engine.incrementTick()
        surface.tick(viewer)

        engine.handleViewerQuit(viewer.uuid)
        assertNull(engine.viewers.get(viewer.uuid))

        surface.cleanupAll()
        verify(exactly = 1) {
            scoreboard.sendObjective(
                viewer.uuid,
                match { it.action == ObjectiveAction.REMOVE && it.name == "placard_bn" },
            )
        }
    }

    @Test
    fun `clearCaches invalidates batch cache and forces config re-evaluation`() {
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val engine = newEngine(scoreboard)
        var scoreValue = 10
        engine.placeholders.register(object : PlaceholderProvider {
            override val id = "score"
            override val affinity = ThreadAffinity.ANY
            override fun resolve(viewer: ViewerSession, args: String) = PlaceholderValue(scoreValue.toString())
        })

        val surface = BelownameSurface(engine)
        val profile = SimpleProfile(
            id = "default",
            priority = 0,
            condition = Condition { true },
            surfaces = mapOf("belowname" to BelownameConfig(number = "<ph:score>", text = "<gold>pts</gold>")),
        )
        engine.profiles.replaceAll(listOf(profile))

        val caps = ViewerCapabilities(769, true, true, true, true, true)
        val viewer = engine.handleViewerJoin(UUID.randomUUID(), "Kai", caps)
        surface.onViewerJoin(viewer)

        engine.incrementTick()
        surface.tick(viewer)
        verify(exactly = 1) { scoreboard.sendScore(viewer.uuid, match { it.entry == "Kai" && it.score == 10 }) }

        scoreValue = 25
        surface.clearCaches()
        surface.tick(viewer)
        verify(exactly = 1) { scoreboard.sendScore(viewer.uuid, match { it.entry == "Kai" && it.score == 25 }) }
    }

    @Test
    fun `module disable unregisters listener, surface, and config parser before cleanupAll`() {
        val events = mutableListOf<String>()
        val scoreboard = mockk<ScoreboardPackets>(relaxed = true)
        val engine = newEngine(scoreboard, onUnregisterListener = { events.add("unregisterListener") })
        every { scoreboard.sendObjective(any(), match { it.action == ObjectiveAction.REMOVE }) } answers {
            events.add("remove:surfaceNull=${engine.surface("belowname") == null}")
        }

        val module = BelownameModule()
        engine.modules.register(module)
        engine.modules.enableModule(module)
        val registeredSurface = engine.surface("belowname")
        assertNotNull(registeredSurface)

        val profilesDir = tempDir.resolve("profiles")
        Files.createDirectories(profilesDir)
        Files.writeString(
            profilesDir.resolve("default.yml"),
            """
            priority: 0
            condition: "true"
            belowname:
              enabled: true
              number: "10"
              text: "<red>HP</red>"
            """.trimIndent(),
        )
        engine.reload()
        assertNotNull(engine.profiles.get("default")?.surfaceConfig("belowname"))

        val caps = ViewerCapabilities(769, true, true, true, true, true)
        val viewer = engine.handleViewerJoin(UUID.randomUUID(), "Mod", caps)
        registeredSurface!!.onViewerJoin(viewer)
        engine.incrementTick()
        registeredSurface.tick(viewer)

        module.disable()

        assertEquals(listOf("unregisterListener", "remove:surfaceNull=true"), events)
        assertNull(engine.surface("belowname"))

        engine.reload()
        assertFalse(engine.profiles.get("default")?.surfaceConfig("belowname") != null)
    }
}
