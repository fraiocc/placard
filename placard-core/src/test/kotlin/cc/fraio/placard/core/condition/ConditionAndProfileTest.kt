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
}
