package cc.fraio.placard.core.condition

import cc.fraio.placard.api.placeholder.PlaceholderProvider
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.placeholder.PlaceholderRegistryImpl
import cc.fraio.placard.core.profile.ProfileRegistryImpl
import cc.fraio.placard.core.profile.SimpleProfile
import cc.fraio.placard.core.viewer.ViewerSessionImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class ConditionAndProfileTest {
    private val viewer = ViewerSessionImpl(
        uuid = UUID.randomUUID(),
        name = "Tester",
        capabilities = ViewerCapabilities(773, true, true, true, true, false),
    )

    @Test
    fun `parses compound condition expressions`() {
        val placeholders = PlaceholderRegistryImpl()
        placeholders.register(object : PlaceholderProvider {
            override val id: String = "level"
            override val affinity: ThreadAffinity = ThreadAffinity.ANY
            override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue = PlaceholderValue("15")
        })
        val conditions = ConditionRegistryImpl(
            placeholders = placeholders,
            permissionChecker = { _, perm -> perm == "placard.vip" },
            worldResolver = { "survival" },
        )

        assertTrue(conditions.parse("permission:placard.vip and world:survival").evaluate(viewer))
        assertFalse(conditions.parse("permission:placard.vip and world:nether").evaluate(viewer))
        assertTrue(conditions.parse("placeholder:level>=10 and !world:nether").evaluate(viewer))
    }

    @Test
    fun `selects highest priority matching profile and respects override`() {
        val registry = ProfileRegistryImpl()
        registry.register(SimpleProfile("default", 0, { true }, emptyMap()))
        registry.register(SimpleProfile("vip", 10, { true }, emptyMap()))
        registry.register(SimpleProfile("admin", 20, { false }, emptyMap()))

        assertEquals("vip", registry.selectFor(viewer)?.id)
        assertEquals("admin", registry.selectFor(viewer, overrideId = "admin")?.id)
    }

    @Test
    fun `evaluates extended placeholder operators, shorthand, and quoted values`() {
        val placeholders = PlaceholderRegistryImpl()
        fun reg(id: String, value: String) {
            placeholders.register(object : PlaceholderProvider {
                override val id: String = id
                override val affinity: ThreadAffinity = ThreadAffinity.ANY
                override fun resolve(viewer: ViewerSession, args: String) = PlaceholderValue(value)
            })
        }
        reg("rank", "Grand Master")
        reg("world", "arena_pvp_1")
        reg("health", "12")
        reg("max_health", "20")
        reg("level", "35")

        val conditions = ConditionRegistryImpl(
            placeholders = placeholders,
            permissionChecker = { _, p -> p == "group.vip" || p == "group.donor" },
            worldResolver = { "arena_pvp_1" },
        )

        assertTrue(conditions.parse("""placeholder:rank == "Grand Master"""").evaluate(viewer))
        assertTrue(conditions.parse("""%rank% contains "master" and %world% startsWith arena_""").evaluate(viewer))
        assertTrue(conditions.parse("%world% endsWith _1 and %world% matches ^arena_pvp_\\d+$").evaluate(viewer))
        assertTrue(conditions.parse("%world% in lobby,arena_pvp_1,hub").evaluate(viewer))
        assertFalse(conditions.parse("%world% in lobby,hub").evaluate(viewer))
        assertTrue(conditions.parse("%level% between 10..50").evaluate(viewer))
        assertFalse(conditions.parse("%level% between 40..50").evaluate(viewer))
        assertTrue(conditions.parse("%health% < %max_health%").evaluate(viewer))
        assertFalse(conditions.parse("%health% >= %max_health%").evaluate(viewer))
    }

    @Test
    fun `evaluates built-in core conditions (world wildcards, permissions, protocol, client, player, profile, surface)`() {
        val conditions = ConditionRegistryImpl(
            placeholders = PlaceholderRegistryImpl(),
            permissionChecker = { _, p -> p == "group.vip" || p == "group.donor" },
            worldResolver = { "arena_duel_3" },
        )
        viewer.activeProfile = SimpleProfile("vip", 10, { true }, emptyMap())
        viewer.setSurfaceEnabled("bossbar", false)

        assertTrue(conditions.parse("world:lobby,arena_*").evaluate(viewer))
        assertFalse(conditions.parse("world:lobby,survival").evaluate(viewer))
        assertTrue(conditions.parse("any_permission:group.admin,group.vip").evaluate(viewer))
        assertTrue(conditions.parse("all_permissions:group.vip,group.donor").evaluate(viewer))
        assertFalse(conditions.parse("all_permissions:group.vip,group.admin").evaluate(viewer))
        assertTrue(conditions.parse("player:alice,tester").evaluate(viewer))
        assertTrue(conditions.parse("uuid:${viewer.uuid}").evaluate(viewer))
        assertTrue(conditions.parse("profile:vip,mvp").evaluate(viewer))
        assertTrue(conditions.parse("surface:sidebar and !surface:bossbar").evaluate(viewer))
        assertTrue(conditions.parse("protocol:>=769 and protocol:770..775").evaluate(viewer))
        assertFalse(conditions.parse("protocol:>=775").evaluate(viewer))
        assertTrue(conditions.parse("client:objects and client:display and !client:nametag_distance").evaluate(viewer))
    }

    @Test
    fun `aborts catastrophic ReDoS patterns and caps condition nesting depth`() {
        val placeholders = PlaceholderRegistryImpl()
        placeholders.register(object : PlaceholderProvider {
            override val id: String = "evil"
            override val affinity: ThreadAffinity = ThreadAffinity.ANY
            override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue =
                PlaceholderValue("a".repeat(32) + "!")
        })
        val conditions = ConditionRegistryImpl(placeholders, { _, _ -> false }, { "world" })
        val viewer = ViewerSessionImpl(UUID.randomUUID(), "Tester", ViewerCapabilities(773, true, true, true, true, false))

        val startMs = System.currentTimeMillis()
        assertFalse(conditions.parse("%evil% matches ^(a+)+$").evaluate(viewer))
        val elapsedMs = System.currentTimeMillis() - startMs
        assertTrue(elapsedMs < 500L, "ReDoS pattern should abort quickly, took ${elapsedMs}ms")

        val deeplyNested = "(".repeat(200) + "true" + ")".repeat(200)
        assertFalse(conditions.parse(deeplyNested).evaluate(viewer))

        val deepNegation = "!".repeat(200) + "true"
        assertFalse(conditions.parse(deepNegation).evaluate(viewer))
    }
}
