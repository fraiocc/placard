package cc.fraio.placard.api.hologram

import cc.fraio.placard.api.condition.Condition

enum class HologramSource {
    CONFIG,
    API,
}

data class HologramLocation(
    val world: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float = 0f,
    val pitch: Float = 0f,
)

data class HologramStyle(
    val billboard: String = "CENTER",
    val alignment: String = "CENTER",
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val scaleZ: Float = 1f,
    val translationX: Float = 0f,
    val translationY: Float = 0f,
    val translationZ: Float = 0f,
    val backgroundColor: Int = 0x40000000,
    val textOpacity: Int = 255,
    val lineWidth: Int = 200,
    val shadow: Boolean = false,
    val seeThrough: Boolean = false,
    val defaultBackground: Boolean = false,
)

data class HologramDefinition(
    val id: String,
    val source: HologramSource,
    val location: HologramLocation?,
    val lines: List<String>,
    val viewDistance: Double = 48.0,
    val condition: Condition? = null,
    val conditionExpression: String? = null,
    val style: HologramStyle = HologramStyle(),
    val clickActions: List<String> = emptyList(),
    val clickDistance: Double = 6.0,
    val hoverActions: List<String> = emptyList(),
    val hoverLines: List<String> = emptyList(),
    val hoverScale: Float = 1.0f,
    val hoverDistance: Double = 6.0,
)

interface HologramRegistry {
    fun get(id: String): HologramDefinition?
    fun all(): Collection<HologramDefinition>
    fun register(definition: HologramDefinition)
    fun unregister(id: String): Boolean
}
