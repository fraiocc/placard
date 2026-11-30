package cc.fraio.placard.api.module

import cc.fraio.placard.api.Placard
import cc.fraio.placard.api.surface.Surface

/**
 * Discovered via [java.util.ServiceLoader] or registered programmatically.
 * Lifecycle methods are invoked on the global/main lifecycle thread, never on Netty threads.
 */
interface PlacardModule {
    val id: String
    fun enable(context: ModuleContext)
    fun disable()
    fun reload()
}

interface ModuleContext {
    val placard: Placard
    fun registerSurface(surface: Surface)
}

interface ModuleManager {
    fun loadedModules(): Collection<PlacardModule>
    fun getModule(id: String): PlacardModule?
    fun isEnabled(id: String): Boolean
}
