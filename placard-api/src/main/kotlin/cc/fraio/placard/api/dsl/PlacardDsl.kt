package cc.fraio.placard.api.dsl

import cc.fraio.placard.api.Placard
import cc.fraio.placard.api.action.Action
import cc.fraio.placard.api.action.ActionContext
import cc.fraio.placard.api.condition.Condition
import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.HologramLocation
import cc.fraio.placard.api.hologram.HologramPage
import cc.fraio.placard.api.hologram.HologramSource
import cc.fraio.placard.api.hologram.HologramStyle
import cc.fraio.placard.api.placeholder.PlaceholderProvider
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity
import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.SurfaceConfig
import cc.fraio.placard.api.text.Animation
import cc.fraio.placard.api.text.IconDefinition
import cc.fraio.placard.api.viewer.ViewerSession

@DslMarker
annotation class PlacardDslMarker

@PlacardDslMarker
class PlacardDsl(private val placard: Placard) {
    fun profile(id: String, block: ProfileDsl.() -> Unit): Profile {
        val built = ProfileDsl(id, placard).apply(block).build()
        placard.profiles.register(built)
        return built
    }

    fun hologram(id: String, block: HologramDsl.() -> Unit): HologramDefinition {
        val built = HologramDsl(id, placard).apply(block).build()
        placard.holograms.register(built)
        return built
    }

    fun spriteIcon(alias: String, atlas: String, sprite: String, fallback: String = "[$alias]"): IconDefinition.Sprite {
        val icon = IconDefinition.Sprite(alias, atlas, sprite, fallback)
        placard.icons.register(icon)
        return icon
    }

    fun headIcon(alias: String, source: String, hat: Boolean = true, fallback: String = "[$alias]"): IconDefinition.Head {
        val icon = IconDefinition.Head(alias, source, hat, fallback)
        placard.icons.register(icon)
        return icon
    }

    fun animation(id: String, intervalTicks: Int, vararg frames: String): Animation {
        val frameList = frames.toList()
        val interval = intervalTicks.coerceAtLeast(1)
        val anim = object : Animation {
            override val id: String = id
            override val intervalTicks: Int = interval
            override fun frameAt(tick: Long): String {
                if (frameList.isEmpty()) return ""
                val idx = Math.floorMod(tick / interval, frameList.size.toLong()).toInt()
                return frameList[idx]
            }
        }
        placard.animations.register(anim)
        return anim
    }

    fun placeholder(
        id: String,
        affinity: ThreadAffinity = ThreadAffinity.ANY,
        perViewer: Boolean = true,
        resolver: (viewer: ViewerSession, args: String) -> PlaceholderValue?,
    ) {
        placard.placeholders.register(object : PlaceholderProvider {
            override val id: String = id
            override val affinity: ThreadAffinity = affinity
            override val perViewer: Boolean = perViewer
            override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue? = resolver(viewer, args)
        })
    }

    fun condition(id: String, factory: (args: String) -> Condition) {
        placard.conditions.register(id, factory)
    }

    fun action(id: String, handler: (viewer: ViewerSession, context: ActionContext) -> Unit) {
        placard.actions.register(object : Action {
            override val id: String = id
            override fun execute(viewer: ViewerSession, context: ActionContext) = handler(viewer, context)
        })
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

    fun parseCondition(expression: String): Condition =
        placard.conditions.parse(expression)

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

@PlacardDslMarker
class HologramDsl(private val id: String, private val placard: Placard) {
    var location: HologramLocation? = null
    var viewDistance: Double = 48.0
    var condition: Condition? = null
    var style: HologramStyle = HologramStyle()
    var clickDistance: Double = 6.0
    var hoverDistance: Double = 6.0
    var hoverScale: Float = 1.0f
    private val lineList = mutableListOf<String>()
    private val pageList = mutableListOf<HologramPage>()
    private val actionList = mutableListOf<String>()
    private val hoverActionList = mutableListOf<String>()
    private val hoverLineList = mutableListOf<String>()

    fun location(world: String, x: Double, y: Double, z: Double, yaw: Float = 0f, pitch: Float = 0f) {
        location = HologramLocation(world, x, y, z, yaw, pitch)
    }

    fun line(text: String) {
        lineList += text
    }

    fun lines(vararg texts: String) {
        lineList.addAll(texts)
    }

    fun conditionExpression(expression: String) {
        condition = placard.conditions.parse(expression)
    }

    fun clickAction(rawAction: String) {
        actionList += rawAction
    }

    fun hoverAction(rawAction: String) {
        hoverActionList += rawAction
    }

    fun hoverLines(vararg texts: String) {
        hoverLineList.addAll(texts)
    }

    fun page(vararg texts: String, clickActions: List<String> = emptyList()) {
        pageList += HologramPage(texts.toList(), clickActions)
    }

    fun style(block: HologramStyleDsl.() -> Unit) {
        style = HologramStyleDsl(style).apply(block).build()
    }

    fun build(): HologramDefinition = HologramDefinition(
        id = id,
        source = HologramSource.API,
        location = location,
        lines = lineList.toList(),
        viewDistance = viewDistance,
        condition = condition,
        style = style,
        clickActions = actionList.toList(),
        clickDistance = clickDistance,
        hoverActions = hoverActionList.toList(),
        hoverLines = hoverLineList.toList(),
        hoverScale = hoverScale,
        hoverDistance = hoverDistance,
        pages = pageList.toList(),
    )
}

@PlacardDslMarker
class HologramStyleDsl(base: HologramStyle = HologramStyle()) {
    var billboard: String = base.billboard
    var alignment: String = base.alignment
    var scaleX: Float = base.scaleX
    var scaleY: Float = base.scaleY
    var scaleZ: Float = base.scaleZ
    var translationX: Float = base.translationX
    var translationY: Float = base.translationY
    var translationZ: Float = base.translationZ
    var backgroundColor: Int = base.backgroundColor
    var textOpacity: Int = base.textOpacity
    var lineWidth: Int = base.lineWidth
    var shadow: Boolean = base.shadow
    var seeThrough: Boolean = base.seeThrough
    var defaultBackground: Boolean = base.defaultBackground

    fun scale(uniform: Float) {
        scaleX = uniform
        scaleY = uniform
        scaleZ = uniform
    }

    fun build(): HologramStyle = HologramStyle(
        billboard = billboard,
        alignment = alignment,
        scaleX = scaleX,
        scaleY = scaleY,
        scaleZ = scaleZ,
        translationX = translationX,
        translationY = translationY,
        translationZ = translationZ,
        backgroundColor = backgroundColor,
        textOpacity = textOpacity,
        lineWidth = lineWidth,
        shadow = shadow,
        seeThrough = seeThrough,
        defaultBackground = defaultBackground,
    )
}

inline fun placard(instance: Placard, block: PlacardDsl.() -> Unit) {
    PlacardDsl(instance).apply(block)
}
