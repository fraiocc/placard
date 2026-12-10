package cc.fraio.placard.core.text

import cc.fraio.placard.api.text.Animation
import cc.fraio.placard.api.text.AnimationRegistry
import java.util.concurrent.ConcurrentHashMap

data class FrameAnimation(
    override val id: String,
    override val intervalTicks: Int,
    val frames: List<String>,
) : Animation {
    override fun frameAt(tick: Long): String {
        if (frames.isEmpty()) return ""
        if (frames.size == 1) return frames[0]
        val interval = intervalTicks.coerceAtLeast(1)
        val index = Math.floorMod(tick / interval, frames.size.toLong()).toInt()
        return frames[index]
    }
}

class AnimationRegistryImpl : AnimationRegistry {
    private val animations = ConcurrentHashMap<String, Animation>()

    override fun get(id: String): Animation? = animations[id]

    override fun all(): Collection<Animation> = animations.values.toList()

    override fun register(animation: Animation) {
        animations[animation.id] = animation
    }

    override fun unregister(id: String): Boolean = animations.remove(id) != null

    fun clear() {
        animations.clear()
    }

    fun replaceAll(next: List<Animation>) {
        val nextIds = next.mapTo(HashSet(next.size)) { it.id }
        next.forEach(::register)
        animations.keys.removeIf { it !in nextIds }
    }
}
