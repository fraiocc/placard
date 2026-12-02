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
    fun `v1 to v2 migration preserves custom user settings`(@TempDir tempDir: Path) {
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
        assertEquals(2, loaded!!.main.schemaVersion)
        assertEquals(false, loaded.main.legacyAmpersandSupport)
        assertEquals(7, loaded.main.surfaceIntervalsTicks["sidebar"])
        assertEquals(1, loaded.main.surfaceIntervalsTicks["nametag"])
        assertEquals(1, loaded.main.surfaceIntervalsTicks["bossbar"])
    }
}
