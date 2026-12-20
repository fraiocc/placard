package cc.fraio.placard.core.converter

import cc.fraio.placard.core.condition.ConditionRegistryImpl
import cc.fraio.placard.core.config.ConfigLoader
import cc.fraio.placard.core.placeholder.PlaceholderRegistryImpl
import cc.fraio.placard.core.scheduler.ScheduledTask
import cc.fraio.placard.core.scheduler.Scheduler
import cc.fraio.placard.core.storage.YamlHologramStorage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.logging.Logger

class PluginConvertersTest {
    private val syncScheduler = object : Scheduler {
        override fun runPlayer(uuid: UUID, task: () -> Unit) = task()
        override fun runGlobal(task: () -> Unit) = task()
        override fun runAt(world: String, x: Double, y: Double, z: Double, task: () -> Unit) = task()
        override fun runAsync(task: () -> Unit) = task()
        override fun runPlayerTimer(uuid: UUID, delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask = noopTask
        override fun runGlobalTimer(delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask = noopTask
        private val noopTask = object : ScheduledTask {
            override fun cancel() {}
            override val isCancelled: Boolean = false
        }
    }

    private fun loadHolograms(targetDir: Path) = YamlHologramStorage(
        targetDir.resolve("holograms"),
        syncScheduler,
        ConditionRegistryImpl(PlaceholderRegistryImpl(), { _, _ -> true }, { "world" }),
        Logger.getAnonymousLogger(),
    ).loadAll().join()
    @Test
    fun `converts TAB config, groups, animations, and bossbars`(@TempDir tempDir: Path) {
        val tabDir = tempDir.resolve("TAB")
        val targetDir = tempDir.resolve("Placard")
        Files.createDirectories(tabDir)

        Files.writeString(
            tabDir.resolve("config.yml"),
            """
            header-footer:
              enabled: true
              designs:
                default:
                  header:
                    - "%animation:title%"
                  footer:
                    - "&7Online: %online%"
            scoreboard-teams:
              enabled: true
              enable-collision: false
              unlimited-nametag-mode:
                enabled: true
              sorting-types:
                - "GROUPS:admin,default"
            scoreboard:
              enabled: true
              scoreboards:
                main:
                  title: "<#E0B11E>Server</#FF0000>"
                  display-condition: "world=world"
                  lines:
                    - "&7Player: %player% (%uuid%)"
                    - "&7Ping: %ping%ms | TPS: %tps% | RAM: %memory-used-gb%"
            bossbar:
              enabled: true
              bars:
                ServerInfo:
                  style: "NOTCHED_10"
                  color: "BLUE"
                  progress: "100"
                  text: "&fWebsite: &bfraio.cc"
            belowname-objective:
              enabled: true
              number: "%health%"
              text: "&c❤"
              fancy-display-players: "&c%health% ❤"
            playerlist-objective:
              enabled: true
              value: "%ping%"
              fancy-value: "&7%ping%ms"
              render-type: INTEGER
            layout:
              enabled: true
              direction: COLUMNS
              empty-slot-ping-value: 1000
              remaining-players-text: "... and %s more"
              layouts:
                default:
                  fixed-slots:
                    - "1|&6Server|self|0"
                  groups:
                    players:
                      slots:
                        - "21-40"
            global-playerlist:
              enabled: true
            """.trimIndent(),
        )
        Files.writeString(
            tabDir.resolve("groups.yml"),
            """
            _DEFAULT_:
              tabprefix: "&7[Member] "
              tagprefix: "&7"
              abovename: "&e★"
            """.trimIndent(),
        )
        Files.writeString(
            tabDir.resolve("animations.yml"),
            """
            title:
              change-interval: 250
              texts:
                - "&ePLACARD"
                - "&bPLACARD"
            """.trimIndent(),
        )

        val result = TabConverter().convert(tabDir, targetDir)
        assertTrue(result.errors.isEmpty())
        assertEquals(listOf("imported_tab"), result.importedProfiles)
        assertEquals(1, result.importedAnimations)
        assertTrue(result.warnings.any { it.contains("global-playerlist", ignoreCase = true) })
        assertTrue(result.warnings.any { it.contains("%tps%", ignoreCase = true) })
        assertTrue(result.warnings.any { it.contains("%memory-used-gb%", ignoreCase = true) })

        val profileNode = ConverterYaml.load(targetDir.resolve("profiles/imported_tab.yml"))
        assertEquals("&fWebsite: &bfraio.cc", profileNode.node("bossbar", "bars", "ServerInfo", "text").string)
        assertEquals("NOTCHED_10", profileNode.node("bossbar", "bars", "ServerInfo", "overlay").string)
        assertEquals("BLUE", profileNode.node("bossbar", "bars", "ServerInfo", "color").string)
        assertEquals("100", profileNode.node("bossbar", "bars", "ServerInfo", "progress").string)
        assertEquals(true, profileNode.node("belowname", "enabled").getBoolean(false))
        assertEquals("<ph:health>", profileNode.node("belowname", "number").string)
        assertEquals("&c❤", profileNode.node("belowname", "text").string)
        assertEquals("&c<ph:health> ❤", profileNode.node("belowname", "fancy-display").string)
        assertEquals(true, profileNode.node("tablist", "objective", "enabled").getBoolean(false))
        assertEquals("<ph:ping>", profileNode.node("tablist", "objective", "value").string)
        assertEquals("&7<ph:ping>ms", profileNode.node("tablist", "objective", "fancy-value").string)
        assertEquals("COLUMNS", profileNode.node("tablist", "layouts", "default", "direction").string)
        assertEquals("&6Server", profileNode.node("tablist", "layouts", "default", "fixed-slots", "1", "text").string)
        assertEquals("self", profileNode.node("tablist", "layouts", "default", "fixed-slots", "1", "skin").string)
        assertEquals(listOf("21-40"), profileNode.node("tablist", "layouts", "default", "groups", "players", "slots").getList(String::class.java))
        assertEquals("DISPLAY", profileNode.node("nametag", "mode").string)
        assertEquals("NEVER", profileNode.node("nametag", "collision").string)
        assertEquals("world:world", profileNode.node("sidebar", "boards", "main", "condition").string)
        assertEquals("<gradient:#E0B11E:#FF0000>Server</gradient>", profileNode.node("sidebar", "boards", "main", "title").string)
        assertEquals(
            listOf("&7Player: <ph:player_name> (<ph:player_uuid>)", "&7Ping: <ph:ping>ms | TPS: %tps% | RAM: %memory-used-gb%"),
            profileNode.node("sidebar", "boards", "main", "lines").getList(String::class.java),
        )
        assertEquals(listOf("<anim:title>"), profileNode.node("tablist", "header").getList(String::class.java))

        val (loaded, configErrors) = ConfigLoader(targetDir).loadAll()
        assertTrue(configErrors.isEmpty(), "Expected generated files to pass ConfigLoader validation: $configErrors")
        assertTrue(loaded!!.animations.any { it.id == "title" && it.intervalTicks == 5 })
    }

    @Test
    fun `converts FeatherBoard scoreboards, settings, list lines, and warns on unsupported features`(@TempDir tempDir: Path) {
        val fbDir = tempDir.resolve("FeatherBoard")
        val boardsDir = fbDir.resolve("scoreboards")
        val effectsDir = fbDir.resolve("effects")
        val targetDir = tempDir.resolve("Placard")
        Files.createDirectories(boardsDir)
        Files.createDirectories(effectsDir)

        Files.writeString(
            fbDir.resolve("config.yml"),
            """
            tweaks:
              hide-score: false
            assigning:
              - 'WORLD'
            resource-pack:
              enabled: true
            """.trimIndent(),
        )
        Files.writeString(effectsDir.resolve("example1.yml"), "frames: []")

        Files.writeString(
            boardsDir.resolve("default.yml"),
            """
            settings:
              label-color: '&e'
              value-color: '&f'
              priority: 10
            images:
              - identifier: "heart-icon"
                file: "images/heart.png"
            title:
              interval: 10
              frames:
                - "&6Title A"
                - "&eTitle B"
            lines:
              header:
                interval: 20
                frames:
                  - "|disabled|Hidden"
                  - "|score:12|visible:true|{{ setting:label-color }}Player: {{ setting:value-color }}{player}"
              spacer:
                frames: []
                interval: 100
              balance:
                interval: 20
                text:
                  - "<scroll width=\"28\">&7Balance: {placeholderapi_vault_eco_balance}</scroll>"
            """.trimIndent(),
        )
        Files.writeString(
            boardsDir.resolve("listboard.yml"),
            """
            lines:
              - frames:
                  - "&bList Title"
                interval: 20
              - frames:
                  - "&7Online: %server_online%"
                interval: 20
            """.trimIndent(),
        )
        Files.writeString(
            boardsDir.resolve("disabled.yml"),
            """
            settings:
              enabled: false
            lines:
              a:
                frames: ["&7Skip"]
            """.trimIndent(),
        )

        val result = FeatherBoardConverter().convert(fbDir, targetDir)
        assertTrue(result.errors.isEmpty())
        assertEquals(listOf("imported_featherboard"), result.importedProfiles)
        assertEquals(1, result.importedAnimations)
        assertTrue(result.warnings.any { it.contains("effect tags", ignoreCase = true) })
        assertTrue(result.warnings.any { it.contains("images", ignoreCase = true) })
        assertTrue(result.warnings.any { it.contains("score metadata", ignoreCase = true) })
        assertTrue(result.warnings.any { it.contains("disabled", ignoreCase = true) })
        assertTrue(result.warnings.any { it.contains("resource-pack.enabled", ignoreCase = true) })
        assertTrue(result.warnings.any { it.contains("effects/*.yml", ignoreCase = true) })

        val profileNode = ConverterYaml.load(targetDir.resolve("profiles/imported_featherboard.yml"))
        assertEquals(10, profileNode.node("sidebar", "boards", "default", "priority").int)
        assertEquals("default", profileNode.node("sidebar", "boards", "default", "number-format").string)
        assertEquals("world:listboard", profileNode.node("sidebar", "boards", "listboard", "condition").string)
        assertEquals("<anim:fb_default_title>", profileNode.node("sidebar", "boards", "default", "title").string)
        assertEquals(
            listOf("&ePlayer: &f<ph:player_name>", "", "&7Balance: %vault_eco_balance%"),
            profileNode.node("sidebar", "boards", "default", "lines").getList(String::class.java),
        )
        assertEquals("&bList Title", profileNode.node("sidebar", "boards", "listboard", "title").string)
        assertEquals(
            listOf("&7Online: %server_online%"),
            profileNode.node("sidebar", "boards", "listboard", "lines").getList(String::class.java),
        )
        assertTrue(profileNode.node("sidebar", "boards", "disabled").virtual())

        val (_, configErrors) = ConfigLoader(targetDir).loadAll()
        assertTrue(configErrors.isEmpty(), "Expected generated FeatherBoard profile to pass ConfigLoader: $configErrors")
    }

    @Test
    fun `converts DecentHolograms with actions and warns on multi-page and icons`(@TempDir tempDir: Path) {
        val dhDir = tempDir.resolve("DecentHolograms")
        val holosDir = dhDir.resolve("holograms")
        val targetDir = tempDir.resolve("Placard")
        Files.createDirectories(holosDir)

        Files.writeString(
            holosDir.resolve("spawn.yml"),
            """
            location: "world:10,5:65,0:-3,25"
            enabled: true
            display-range: 32
            permission: "server.spawn"
            pages:
              - lines:
                  - content: "#ICON: DIAMOND"
                  - content: "&6Welcome!"
                actions:
                  LEFT:
                    - "MESSAGE:&aHello!"
                    - "CONSOLE:give %player% apple 1"
                    - "NEXT_PAGE"
              - lines:
                  - content: "Page 2"
            """.trimIndent(),
        )

        val result = DecentHologramsConverter().convert(dhDir, targetDir)
        assertTrue(result.errors.isEmpty())
        assertEquals(listOf("spawn"), result.importedHolograms)
        assertTrue(result.warnings.any { it.contains("only page 1", ignoreCase = true) })
        assertTrue(result.warnings.any { it.contains("#ICON:", ignoreCase = true) })

        val loadedHolos = loadHolograms(targetDir)
        assertEquals(1, loadedHolos.size)
        val loadedSpawn = loadedHolos.single()
        assertEquals("spawn", loadedSpawn.id)
        assertEquals("world", loadedSpawn.location?.world)
        assertEquals(10.5, loadedSpawn.location?.x)
        assertEquals("permission:server.spawn", loadedSpawn.conditionExpression)
        assertEquals(listOf("&6Welcome!"), loadedSpawn.lines)
        assertEquals(listOf("[message] &aHello!", "[command] give %player% apple 1"), loadedSpawn.clickActions)
    }

    @Test
    fun `converts FancyHolograms TEXT holograms and skips ITEM holograms`(@TempDir tempDir: Path) {
        val fhDir = tempDir.resolve("FancyHolograms")
        val targetDir = tempDir.resolve("Placard")
        Files.createDirectories(fhDir)

        Files.writeString(
            fhDir.resolve("holograms.yml"),
            """
            holograms:
              welcome:
                type: TEXT
                location:
                  world: world
                  x: 1.5
                  y: 70.0
                  z: -2.5
                  yaw: 90.0
                  pitch: 0.0
                visibility_distance: -1
                visibility: PERMISSION_NEEDED
                linkedNpc: balik
                billboard: FIXED
                text_alignment: LEFT
                scale_x: 1.5
                scale_y: 1.5
                scale_z: 1.5
                translation_y: 0.25
                background: transparent
                text_shadow: true
                see_through: true
                line_width: 250
                text:
                  - "<gold>Welcome!</gold>"
              floating_sword:
                type: ITEM
                location:
                  world: world
                  x: 0.0
                  y: 70.0
                  z: 0.0
            """.trimIndent(),
        )

        val result = FancyHologramsConverter().convert(fhDir, targetDir)
        assertTrue(result.errors.isEmpty())
        assertEquals(listOf("welcome"), result.importedHolograms)
        assertTrue(result.warnings.any { it.contains("ITEM", ignoreCase = true) })
        assertTrue(result.warnings.any { it.contains("linkedNpc", ignoreCase = true) })

        val loadedHolos = loadHolograms(targetDir)
        assertEquals(1, loadedHolos.size)
        val loadedWelcome = loadedHolos.single()
        assertEquals("welcome", loadedWelcome.id)
        assertEquals(48.0, loadedWelcome.viewDistance)
        assertEquals("permission:fancyholograms.viewhologram.welcome", loadedWelcome.conditionExpression)
        assertEquals("FIXED", loadedWelcome.style.billboard)
        assertEquals("LEFT", loadedWelcome.style.alignment)
        assertEquals(0, loadedWelcome.style.backgroundColor)
        assertEquals(true, loadedWelcome.style.shadow)
        assertEquals(250, loadedWelcome.style.lineWidth)
        assertEquals(1.5f, loadedWelcome.style.scaleX)
        assertEquals(0.25f, loadedWelcome.style.translationY)
    }
}
