package cc.fraio.placard.surface.sidebar

import cc.fraio.placard.api.module.ModuleContext
import cc.fraio.placard.api.module.PlacardModule
import cc.fraio.placard.core.PlacardEngine

class SidebarModule : PlacardModule {
    override val id: String = "sidebar"

    private var engine: PlacardEngine? = null
    private var surface: SidebarSurface? = null

    override fun enable(context: ModuleContext) {
        val placardEngine = context.placard as? PlacardEngine ?: return
        placardEngine.registerSurfaceConfigParser("sidebar") { node ->
            SidebarConfig.parse(node, placardEngine.conditions)
        }
        val sb = SidebarSurface(placardEngine)
        engine = placardEngine
        surface = sb
        placardEngine.packetBackend.registerListener(sb)
        context.registerSurface(sb)
    }

    override fun disable() {
        val currentEngine = engine
        val currentSurface = surface
        if (currentEngine != null && currentSurface != null) {
            currentSurface.cleanupAll()
            currentEngine.packetBackend.unregisterListener(currentSurface)
            currentEngine.unregisterSurface(id)
        }
        surface = null
        engine = null
    }

    override fun reload() {
        surface?.clearCaches()
    }
}
