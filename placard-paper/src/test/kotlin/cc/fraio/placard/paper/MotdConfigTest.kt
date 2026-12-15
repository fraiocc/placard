package cc.fraio.placard.paper

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.io.BufferedReader
import java.io.StringReader

class MotdConfigTest {
    @Test
    fun `parses global, entry, and maintenance contact fields`() {
        val yaml = """
            enabled: true
            contact: "https://fraio.cc"
            entries:
              - line1: "Hello"
                contact: "discord.gg/fraio"
              - line1: "Default"
            maintenance-motd:
              line1: "Maintenance"
              contact: "status.fraio.cc"
        """.trimIndent()

        val root = YamlConfigurationLoader.builder()
            .source { BufferedReader(StringReader(yaml)) }
            .build()
            .load()
        val cfg = MotdConfig.parse(root)

        assertEquals("https://fraio.cc", cfg.contact)
        assertEquals(2, cfg.entries.size)
        assertEquals("discord.gg/fraio", cfg.entries[0].contact)
        assertNull(cfg.entries[1].contact)
        assertEquals("status.fraio.cc", cfg.maintenanceMotd.contact)
    }
}
