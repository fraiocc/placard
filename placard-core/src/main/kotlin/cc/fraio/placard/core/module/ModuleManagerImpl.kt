package cc.fraio.placard.core.module

import cc.fraio.placard.api.Placard
import cc.fraio.placard.api.module.ModuleContext
import cc.fraio.placard.api.module.ModuleManager
import cc.fraio.placard.api.module.PlacardModule
import cc.fraio.placard.api.surface.Surface
import java.util.ServiceLoader
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Logger

class ModuleManagerImpl(
    private val placard: Placard,
    private val logger: Logger,
    private val onRegisterSurface: (Surface) -> Unit,
) : ModuleManager {
    private val modules = ConcurrentHashMap<String, PlacardModule>()
    private val enabled = ConcurrentHashMap.newKeySet<String>()

    fun discoverAndEnable(classLoader: ClassLoader, disabledIds: Set<String> = emptySet()) {
        val loader = ServiceLoader.load(PlacardModule::class.java, classLoader)
        for (module in loader) {
            modules.putIfAbsent(module.id, module)
        }
        for ((id, module) in modules) {
            if (id !in disabledIds) {
                enableModule(module)
            }
        }
    }

    fun register(module: PlacardModule) {
        modules[module.id] = module
    }

    fun enableModule(module: PlacardModule) {
        if (!enabled.add(module.id)) return
        val ctx = object : ModuleContext {
            override val placard: Placard = this@ModuleManagerImpl.placard
            override fun registerSurface(surface: Surface) {
                onRegisterSurface(surface)
            }
        }
        runCatching {
            module.enable(ctx)
        }.onFailure { err ->
            enabled.remove(module.id)
            logger.severe("Failed to enable module '${module.id}': ${err.message}")
        }
    }

    fun reloadAll() {
        for (id in enabled) {
            val module = modules[id] ?: continue
            runCatching { module.reload() }
                .onFailure { err -> logger.severe("Failed to reload module '$id': ${err.message}") }
        }
    }

    fun disableAll() {
        for (id in enabled.toList()) {
            val module = modules[id] ?: continue
            runCatching { module.disable() }
                .onFailure { err -> logger.warning("Error disabling module '$id': ${err.message}") }
            enabled.remove(id)
        }
    }

    override fun loadedModules(): Collection<PlacardModule> = modules.values.toList()

    override fun getModule(id: String): PlacardModule? = modules[id]

    override fun isEnabled(id: String): Boolean = id in enabled
}
