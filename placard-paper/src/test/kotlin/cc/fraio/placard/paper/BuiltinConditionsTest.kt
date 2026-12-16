package cc.fraio.placard.paper

import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.core.condition.ConditionRegistryImpl
import cc.fraio.placard.core.placeholder.PlaceholderRegistryImpl
import cc.fraio.placard.core.viewer.ViewerSessionImpl
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class BuiltinConditionsTest {
    @Test
    fun `meta condition supports equals, double-equals, not-equals, and presence`() {
        val viewer = ViewerSessionImpl(UUID.randomUUID(), "Alex", ViewerCapabilities(773, true, true, true, true, false))
        val rank = PlayerRankSnapshot(
            primaryGroup = "vip",
            inheritedGroups = setOf("vip", "default"),
            weight = 50,
            prefix = "",
            suffix = "",
            meta = mapOf("tag" to "VIP", "empty" to ""),
        )
        val registry = ConditionRegistryImpl(PlaceholderRegistryImpl(), { _, _ -> false }, { "world" })
        BuiltinConditions.registerAll(registry, { null }, { rank })

        assertTrue(registry.parse("meta:tag=vip").evaluate(viewer))
        assertTrue(registry.parse("meta:tag==vip").evaluate(viewer))
        assertFalse(registry.parse("meta:tag!=vip").evaluate(viewer))
        assertTrue(registry.parse("meta:tag!=admin").evaluate(viewer))
        assertTrue(registry.parse("meta:missing!=admin").evaluate(viewer))
        assertTrue(registry.parse("meta:tag").evaluate(viewer))
        assertFalse(registry.parse("meta:empty").evaluate(viewer))
    }
}
