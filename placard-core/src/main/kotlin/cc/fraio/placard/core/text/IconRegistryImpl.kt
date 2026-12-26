package cc.fraio.placard.core.text

import cc.fraio.placard.api.text.IconDefinition
import cc.fraio.placard.api.text.IconRegistry
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.logging.Logger

class IconRegistryImpl(
    private val logger: Logger,
) : IconRegistry {
    private val icons = ConcurrentHashMap<String, IconDefinition>()
    private val versionCounter = AtomicLong(0L)

    fun version(): Long = versionCounter.get()

    override fun get(alias: String): IconDefinition? = icons[alias]

    override fun all(): Collection<IconDefinition> = icons.values.toList()

    override fun register(icon: IconDefinition) {
        if (icon is IconDefinition.Sprite) {
            if (!KEY_PATTERN.matches(icon.atlas)) {
                logger.warning("Icon '${icon.alias}' has syntactically unusual atlas key '${icon.atlas}'")
            }
            if (!KEY_PATTERN.matches(icon.sprite)) {
                logger.warning("Icon '${icon.alias}' has syntactically unusual sprite key '${icon.sprite}'")
            }
        }
        icons[icon.alias] = icon
        versionCounter.incrementAndGet()
    }

    override fun unregister(alias: String): Boolean {
        val removed = icons.remove(alias) != null
        if (removed) versionCounter.incrementAndGet()
        return removed
    }

    fun clear() {
        icons.clear()
        versionCounter.incrementAndGet()
    }

    fun replaceAll(next: List<IconDefinition>) {
        val nextAliases = next.mapTo(HashSet(next.size)) { it.alias }
        next.forEach(::register)
        if (icons.keys.removeIf { it !in nextAliases }) {
            versionCounter.incrementAndGet()
        }
    }

    private companion object {
        val KEY_PATTERN = Regex("^[a-z0-9_.-]+:[a-z0-9_/.-]+$|^[a-z0-9_/.-]+$")
    }
}
