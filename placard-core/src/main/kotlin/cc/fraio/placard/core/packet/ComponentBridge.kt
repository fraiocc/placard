package cc.fraio.placard.core.packet

import net.kyori.adventure.text.Component

interface ComponentBridge<T> {
    fun toBackend(component: Component): T
    fun toJson(component: Component): String
}
