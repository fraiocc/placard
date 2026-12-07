package cc.fraio.placard.api.condition

import cc.fraio.placard.api.viewer.ViewerSession

fun interface Condition {
    fun evaluate(viewer: ViewerSession): Boolean

    infix fun and(other: Condition): Condition = Condition { viewer ->
        this.evaluate(viewer) && other.evaluate(viewer)
    }

    infix fun or(other: Condition): Condition = Condition { viewer ->
        this.evaluate(viewer) || other.evaluate(viewer)
    }

    operator fun not(): Condition = Condition { viewer ->
        !this.evaluate(viewer)
    }
}

interface ConditionRegistry {
    fun register(id: String, factory: (args: String) -> Condition)
    fun unregister(id: String): Boolean
    fun create(id: String, args: String): Condition?
    fun parse(expression: String): Condition
}
