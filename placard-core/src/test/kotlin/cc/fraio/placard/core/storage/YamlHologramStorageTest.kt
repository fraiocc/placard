package cc.fraio.placard.core.storage

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.HologramLocation
import cc.fraio.placard.api.hologram.HologramSource
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.core.condition.ConditionRegistryImpl
import cc.fraio.placard.core.placeholder.PlaceholderRegistryImpl
import cc.fraio.placard.core.scheduler.ScheduledTask
import cc.fraio.placard.core.scheduler.Scheduler
import cc.fraio.placard.core.viewer.ViewerSessionImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.logging.Logger

class YamlHologramStorageTest {
    private val syncScheduler = object : Scheduler {
        override fun runPlayer(uuid: UUID, task: () -> Unit) = task()
        override fun runGlobal(task: () -> Unit) = task()
        override fun runAt(world: String, x: Double, y: Double, z: Double, task: () -> Unit) = task()
        override fun runAsync(task: () -> Unit) = task()
        override fun runPlayerTimer(uuid: UUID, delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask =
            object : ScheduledTask {
                override fun cancel() {}
                override val isCancelled: Boolean = false
            }
        override fun runGlobalTimer(delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask =
            object : ScheduledTask {
                override fun cancel() {}
                override val isCancelled: Boolean = false
            }
    }

    private fun newConditions(): ConditionRegistryImpl =
        ConditionRegistryImpl(
            placeholders = PlaceholderRegistryImpl(),
            permissionChecker = { _, perm -> perm == "placard.vip" },
            worldResolver = { "world" },
        )

    @Test
    fun `skips broken yaml file while loading valid holograms`(@TempDir tempDir: Path) {
        Files.writeString(
            tempDir.resolve("valid.yml"),
            """
            id: valid
            view-distance: 32.0
            location:
              world: world
              x: 1.0
              y: 65.0
              z: 2.0
            lines:
              - "Hello"
            """.trimIndent(),
        )
        Files.writeString(
            tempDir.resolve("broken.yml"),
            "id: [\nunclosed: {yaml",
        )

        val storage = YamlHologramStorage(tempDir, syncScheduler, newConditions(), Logger.getAnonymousLogger())
        val loaded = storage.loadAll().join()

        assertEquals(1, loaded.size)
        assertEquals("valid", loaded.first().id)
    }

    @Test
    fun `round-trips click-actions and condition`(@TempDir tempDir: Path) {
        val conditions = newConditions()
        val storage = YamlHologramStorage(tempDir, syncScheduler, conditions, Logger.getAnonymousLogger())
        val def = HologramDefinition(
            id = "portal",
            source = HologramSource.CONFIG,
            location = HologramLocation("world", 10.5, 70.0, -5.5, 90f, 0f),
            lines = listOf("<gold>Click me</gold>"),
            viewDistance = 40.0,
            condition = conditions.parse("permission:placard.vip"),
            conditionExpression = "permission:placard.vip",
            clickActions = listOf("[message] <gold>Hello!</gold>", "[command] say %player%"),
        )

        storage.save(def).join()
        val loaded = storage.loadAll().join()

        assertEquals(1, loaded.size)
        val roundTripped = loaded.first()
        assertEquals("portal", roundTripped.id)
        assertEquals(listOf("[message] <gold>Hello!</gold>", "[command] say %player%"), roundTripped.clickActions)
        assertEquals("permission:placard.vip", roundTripped.conditionExpression)
        assertNotNull(roundTripped.condition)

        val viewer = ViewerSessionImpl(
            uuid = UUID.randomUUID(),
            name = "Alex",
            capabilities = ViewerCapabilities(
                protocolVersion = 773,
                supportsObjectComponents = true,
                supportsDisplayEntities = true,
                supportsNumberFormat = true,
                supportsListOrder = true,
                supportsNameTagDistanceAttribute = false,
            ),
        )
        assertTrue(roundTripped.condition!!.evaluate(viewer))

        val otherConditions = ConditionRegistryImpl(
            placeholders = PlaceholderRegistryImpl(),
            permissionChecker = { _, _ -> false },
            worldResolver = { "world" },
        )
        val deniedStorage = YamlHologramStorage(tempDir, syncScheduler, otherConditions, Logger.getAnonymousLogger())
        val denied = deniedStorage.loadAll().join().first()
        assertFalse(denied.condition!!.evaluate(viewer))
    }
}
