package cc.fraio.placard.api.dsl

import cc.fraio.placard.api.Placard
import cc.fraio.placard.api.condition.Condition
import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.SurfaceConfig

@DslMarker
annotation class PlacardDslMarker

@PlacardDslMarker
class PlacardDsl(private val placard: Placard) {
    fun profile(id: String, block: ProfileDsl.() -> Unit): Profile {
        val builder = ProfileDsl(id, placard).apply(block)
        val built = builder.build()
        placard.profiles.register(built)
        return built
    }
}

@PlacardDslMarker
class ProfileDsl(private val id: String, private val placard: Placard) {
    var priority: Int = 0
    var condition: Condition = Condition { true }
    private val surfaces = mutableMapOf<String, SurfaceConfig>()

    fun surface(config: SurfaceConfig) {
        surfaces[config.surfaceId] = config
    }

    fun permission(node: String): Condition =
        placard.conditions.create("permission", node) ?: Condition { false }

    fun world(name: String): Condition =
        placard.conditions.create("world", name) ?: Condition { false }

    fun placeholder(expression: String): Condition =
        placard.conditions.create("placeholder", expression) ?: Condition { false }

    fun build(): Profile = DslProfile(id, priority, condition, surfaces.toMap())

    private class DslProfile(
        override val id: String,
        override val priority: Int,
        override val condition: Condition,
        private val surfaces: Map<String, SurfaceConfig>,
    ) : Profile {
        override fun surfaceConfig(surfaceId: String): SurfaceConfig? = surfaces[surfaceId]
    }
}

inline fun placard(instance: Placard, block: PlacardDsl.() -> Unit) {
    PlacardDsl(instance).apply(block)
}
