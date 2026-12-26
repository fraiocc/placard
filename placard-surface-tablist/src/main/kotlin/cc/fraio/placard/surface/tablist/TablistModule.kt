package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.module.ModuleContext
import cc.fraio.placard.api.module.PlacardModule
import cc.fraio.placard.core.PlacardEngine

class TablistModule : PlacardModule {
    override val id: String = "tablist"

    private var engine: PlacardEngine? = null
    private var surface: TablistSurface? = null

    override fun enable(context: ModuleContext) {
        val placardEngine = context.placard as? PlacardEngine ?: return
        placardEngine.registerSurfaceConfigParser("tablist") { node ->
            TablistConfig.parse(node, placardEngine.conditions)
        }
        val tab = TablistSurface(placardEngine)
        engine = placardEngine
        surface = tab
        placardEngine.packetBackend.registerListener(tab)
        context.registerSurface(tab)
    }

    override fun disable() {
        val currentEngine = engine
        val currentSurface = surface
        surface = null
        engine = null
        if (currentEngine != null && currentSurface != null) {
            currentEngine.packetBackend.unregisterListener(currentSurface)
            currentEngine.unregisterSurface(id)
            currentEngine.unregisterSurfaceConfigParser(id)
            currentSurface.cleanupAll()
        }
    }

    override fun reload() {
        surface?.clearCaches()
    }
}
