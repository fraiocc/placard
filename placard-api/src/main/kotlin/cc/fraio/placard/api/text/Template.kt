package cc.fraio.placard.api.text

import cc.fraio.placard.api.viewer.ViewerSession
import net.kyori.adventure.text.Component

interface Template {
    val raw: String
    val isStatic: Boolean
    fun render(context: RenderContext): Component
}

interface TemplateCompiler {
    fun compile(raw: String): Template
    fun renderUncached(raw: String, context: RenderContext): Component
}

data class RenderContext(
    val viewer: ViewerSession,
    val tick: Long,
    val targetUuid: java.util.UUID? = null,
)

sealed interface IconDefinition {
    val alias: String
    val fallback: String

    data class Sprite(
        override val alias: String,
        val atlas: String,
        val sprite: String,
        override val fallback: String,
    ) : IconDefinition

    data class Head(
        override val alias: String,
        val source: String,
        val hat: Boolean = true,
        override val fallback: String,
    ) : IconDefinition
}

interface IconRegistry {
    fun get(alias: String): IconDefinition?
    fun all(): Collection<IconDefinition>
    fun register(icon: IconDefinition)
    fun unregister(alias: String): Boolean
}

interface Animation {
    val id: String
    val intervalTicks: Int
    fun frameAt(tick: Long): String
}

interface AnimationRegistry {
    fun get(id: String): Animation?
    fun all(): Collection<Animation>
    fun register(animation: Animation)
    fun unregister(id: String): Boolean
}
