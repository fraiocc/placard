package cc.fraio.placard.core.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ConfigLoaderTest {
    @Test
    fun `rejects invalid hex colors in config`(@TempDir tempDir: Path) {
        Files.writeString(
            tempDir.resolve("config.yml"),
            """
            schema-version: 2
            language: en
            colors:
              primary: "not-a-hex"
              secondary: "#3ee0d0"
              error: "#ff6b6b"
            """.trimIndent(),
        )

        val (loaded, errors) = ConfigLoader(tempDir).loadAll()
        assertNull(loaded)
        assertTrue(errors.any { it.path == "colors.primary" })
    }

    @Test
    fun `loads valid custom colors from config`(@TempDir tempDir: Path) {
        Files.writeString(
            tempDir.resolve("config.yml"),
            """
            schema-version: 2
            language: en
            colors:
              primary: "#112233"
              secondary: "#445566"
              error: "#778899"
            """.trimIndent(),
        )

        val (loaded, errors) = ConfigLoader(tempDir).loadAll()
        assertTrue(errors.isEmpty())
        assertNotNull(loaded)
        assertEquals("#112233", loaded!!.main.colors.primary)
        assertEquals("#445566", loaded.main.colors.secondary)
        assertEquals("#778899", loaded.main.colors.error)
    }

    @Test
    fun `v1 migration preserves custom user settings and merges new intervals`(@TempDir tempDir: Path) {
        Files.writeString(
            tempDir.resolve("config.yml"),
            """
            schema-version: 1
            language: en
            legacy-ampersand: false
            update-intervals:
              sidebar: 7
            """.trimIndent(),
        )

        val (loaded, errors) = ConfigLoader(tempDir).loadAll()
        assertTrue(errors.isEmpty())
        assertNotNull(loaded)
        assertEquals(ConfigLoader.CURRENT_SCHEMA_VERSION, loaded!!.main.schemaVersion)
        assertEquals(false, loaded.main.legacyAmpersandSupport)
        assertEquals(7, loaded.main.surfaceIntervalsTicks["sidebar"])
        assertEquals(1, loaded.main.surfaceIntervalsTicks["nametag"])
        assertEquals(1, loaded.main.surfaceIntervalsTicks["bossbar"])
        assertEquals(1, loaded.main.surfaceIntervalsTicks["belowname"])
    }

    @Test
    fun `replaces unmodified file with updated defaults while preserving edited files`(@TempDir tempDir: Path) {
        val updater = ConfigUpdater(tempDir)
        val file = tempDir.resolve("lang/en.yml")

        val v1 = """
            config-version: 1
            prefix: "<gold>Old</gold>"
            greeting: "Hello"
        """.trimIndent() + "\n"
        val v2 = """
            config-version: 2
            prefix: "<blue>New</blue>"
            greeting: "Hello v2"
            farewell: "Goodbye"
        """.trimIndent() + "\n"

        assertEquals(SyncOutcome.CREATED, updater.sync(file, "lang/en.yml", v1, "config-version", 1))
        assertEquals(SyncOutcome.REPLACED_DEFAULT, updater.sync(file, "lang/en.yml", v2, "config-version", 2))
        assertTrue(Files.readString(file).contains("<blue>New</blue>"))

        // User edits prefix and removes farewell -> next sync preserves user's prefix and adds new keys only
        Files.writeString(
            file,
            """
            config-version: 2
            prefix: "<green>Custom</green>"
            greeting: "Custom Hello"
            """.trimIndent() + "\n",
        )
        val v3 = """
            config-version: 3
            prefix: "<purple>BrandNew</purple>"
            greeting: "Hello v3"
            farewell: "Goodbye"
            extra: "Added in v3"
        """.trimIndent() + "\n"

        assertEquals(SyncOutcome.MERGED_MISSING, updater.sync(file, "lang/en.yml", v3, "config-version", 3))
        val merged = Files.readString(file)
        assertTrue(merged.contains("<green>Custom</green>"))
        assertTrue(merged.contains("Custom Hello"))
        assertTrue(merged.contains("farewell: Goodbye"))
        assertTrue(merged.contains("extra: Added in v3"))
        assertTrue(merged.contains("config-version: 3"))
    }
}
