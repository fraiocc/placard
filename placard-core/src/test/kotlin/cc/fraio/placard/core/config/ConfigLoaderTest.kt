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
        assertEquals(ConfigLoader.LEGACY_SCHEMA_VERSION, loaded!!.main.schemaVersion)
        assertEquals(false, loaded.main.useNewConfigSystem)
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

    @Test
    fun `fresh install creates modular layout with translations, database dir, and versioned icons`(@TempDir tempDir: Path) {
        val (loaded, errors) = ConfigLoader(tempDir).loadAll()
        assertTrue(errors.isEmpty(), "Unexpected errors: $errors")
        assertNotNull(loaded)
        assertEquals(true, loaded!!.main.useNewConfigSystem)
        assertEquals(ConfigLoader.CURRENT_SCHEMA_VERSION, loaded.main.schemaVersion)

        assertTrue(Files.isDirectory(tempDir.resolve("translations")))
        assertTrue(Files.exists(tempDir.resolve("translations/en.yml")))
        assertTrue(Files.exists(tempDir.resolve("translations/tr.yml")))
        assertTrue(Files.isDirectory(tempDir.resolve("database")))
        assertTrue(Files.exists(tempDir.resolve("profiles/default/profile.yml")))
        assertTrue(Files.exists(tempDir.resolve("profiles/default/scoreboard.yml")))
        assertTrue(Files.exists(tempDir.resolve("profiles/default/tablist.yml")))
        assertTrue(Files.exists(tempDir.resolve("profiles/default/nametag.yml")))
        assertTrue(Files.exists(tempDir.resolve("profiles/default/bossbar.yml")))
        assertTrue(Files.exists(tempDir.resolve("profiles/default/belowname.yml")))

        val iconAliases = loaded.icons.map { it.alias }.toSet()
        assertTrue(iconAliases.size >= 80, "Expected comprehensive default icons, got ${iconAliases.size}")
        assertTrue("coin" in iconAliases)
        assertTrue("heart" in iconAliases)
        assertTrue("diamond_spear" in iconAliases)
        assertTrue("golden_dandelion" in iconAliases)
        assertTrue("sulfur_cube_bucket" in iconAliases)
        assertTrue("disc_flurry" in iconAliases)

        val defaultProfile = loaded.profiles.single { it.id == "default" }
        assertEquals(true, defaultProfile.rawNode.node("sidebar", "enabled").getBoolean(false))
        assertEquals(false, defaultProfile.rawNode.node("bossbar", "enabled").getBoolean(true))
    }

    @Test
    fun `enabling use-new-config-system backs up legacy files to dot-old and migrates losslessly`(@TempDir tempDir: Path) {
        Files.createDirectories(tempDir.resolve("lang"))
        Files.createDirectories(tempDir.resolve("profiles"))
        Files.writeString(
            tempDir.resolve("config.yml"),
            """
            schema-version: 3
            use-new-config-system: true
            language: tr
            legacy-ampersand: false
            debug: true
            update-checker: false
            disabled-modules:
              - bossbar
            update-intervals:
              sidebar: 5
            colors:
              primary: "#123456"
              secondary: "#654321"
              error: "#abcdef"
            """.trimIndent(),
        )
        Files.writeString(tempDir.resolve("lang/tr.yml"), "config-version: 3\nprefix: \"<gold>Ozel</gold>\"\n")
        Files.writeString(tempDir.resolve("placard.db"), "sqlite-bytes")
        Files.writeString(tempDir.resolve("placard.db-wal"), "wal-bytes")
        Files.writeString(tempDir.resolve("placard.db-shm"), "shm-bytes")
        Files.writeString(
            tempDir.resolve("profiles/vip.yml"),
            """
            id: vip
            priority: 20
            condition: "permission:group.vip"
            sidebar:
              enabled: true
              title: "<gold>VIP</gold>"
              lines:
                - "Hello VIP"
            tablist:
              enabled: false
              player-format: "<gold><ph:player_name></gold>"
            """.trimIndent(),
        )

        val (loaded, errors) = ConfigLoader(tempDir).loadAll()
        assertTrue(errors.isEmpty(), "Unexpected errors: $errors")
        assertNotNull(loaded)
        assertEquals(true, loaded!!.main.useNewConfigSystem)
        assertEquals("tr", loaded.main.language)
        assertEquals(false, loaded.main.legacyAmpersandSupport)
        assertEquals(true, loaded.main.debug)
        assertEquals(false, loaded.main.updateChecker)
        assertEquals(setOf("bossbar"), loaded.main.disabledModules)
        assertEquals(5, loaded.main.surfaceIntervalsTicks["sidebar"])
        assertEquals("#123456", loaded.main.colors.primary)

        // Backup exists in .old/<timestamp>/
        val oldDir = tempDir.resolve(".old")
        assertTrue(Files.isDirectory(oldDir))
        val backupDirs = Files.list(oldDir).use { it.toList() }
        assertEquals(1, backupDirs.size)
        assertTrue(Files.exists(backupDirs.single().resolve("config.yml")))
        assertTrue(Files.exists(backupDirs.single().resolve("profiles/vip.yml")))
        assertTrue(Files.exists(backupDirs.single().resolve("placard.db")))

        // New layout files migrated cleanly
        assertTrue(Files.exists(tempDir.resolve("database/placard.db")))
        assertTrue(Files.exists(tempDir.resolve("database/placard.db-wal")))
        assertTrue(Files.exists(tempDir.resolve("database/placard.db-shm")))
        assertTrue(!Files.exists(tempDir.resolve("placard.db")))
        assertTrue(Files.exists(tempDir.resolve("translations/tr.yml")))
        assertTrue(!Files.exists(tempDir.resolve("lang")))
        assertTrue(Files.exists(tempDir.resolve("profiles/vip/profile.yml")))
        assertTrue(Files.exists(tempDir.resolve("profiles/vip/scoreboard.yml")))
        assertTrue(Files.exists(tempDir.resolve("profiles/vip/tablist.yml")))
        assertTrue(!Files.exists(tempDir.resolve("profiles/vip.yml")))

        val vip = loaded.profiles.single { it.id == "vip" }
        assertEquals(20, vip.priority)
        assertEquals("permission:group.vip", vip.conditionExpression)
        assertEquals(true, vip.rawNode.node("sidebar", "enabled").getBoolean(false))
        assertEquals(false, vip.rawNode.node("tablist", "enabled").getBoolean(true))
        assertEquals("<gold>VIP</gold>", vip.rawNode.node("sidebar", "title").string)
    }

    @Test
    fun `creates and deletes modular and legacy profiles safely`(@TempDir tempDir: Path) {
        val loader = ConfigLoader(tempDir)
        assertEquals(false, loader.createProfile("create", true))
        assertEquals(false, loader.createProfile("delete", true))
        assertEquals(false, loader.createProfile("../evil", true))

        assertEquals(true, loader.createProfile("vip", useNewSystem = true))
        assertEquals(false, loader.createProfile("vip", useNewSystem = true))
        assertTrue(Files.exists(tempDir.resolve("profiles/vip/profile.yml")))
        assertTrue(Files.exists(tempDir.resolve("profiles/vip/scoreboard.yml")))
        assertTrue(Files.exists(tempDir.resolve("profiles/vip/tablist.yml")))
        assertTrue(Files.exists(tempDir.resolve("profiles/vip/nametag.yml")))

        val (loaded, errors) = loader.loadAll()
        assertTrue(errors.isEmpty(), "Unexpected errors: $errors")
        val vip = loaded!!.profiles.single { it.id == "vip" }
        assertEquals("permission:placard.profile.vip", vip.conditionExpression)

        assertEquals(true, loader.deleteProfile("vip"))
        assertEquals(false, loader.deleteProfile("vip"))
        assertTrue(!Files.exists(tempDir.resolve("profiles/vip")))

        assertEquals(true, loader.createProfile("legacy_rank", useNewSystem = false))
        assertTrue(Files.exists(tempDir.resolve("profiles/legacy_rank.yml")))
        assertEquals(true, loader.deleteProfile("legacy_rank"))
        assertTrue(!Files.exists(tempDir.resolve("profiles/legacy_rank.yml")))
    }
}
