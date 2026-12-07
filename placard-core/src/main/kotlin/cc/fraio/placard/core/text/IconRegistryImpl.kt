package cc.fraio.placard.core.text

import cc.fraio.placard.api.text.IconDefinition
import cc.fraio.placard.api.text.IconRegistry
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Logger

class IconRegistryImpl(
    private val logger: Logger,
) : IconRegistry {
    private val icons = ConcurrentHashMap<String, IconDefinition>()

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
    }

    override fun unregister(alias: String): Boolean = icons.remove(alias) != null

    fun clear() {
        icons.clear()
    }

    fun replaceAll(next: List<IconDefinition>) {
        val nextAliases = next.mapTo(HashSet(next.size)) { it.alias }
        next.forEach(::register)
        icons.keys.removeIf { it !in nextAliases }
    }

    private companion object {
        val KEY_PATTERN = Regex("^[a-z0-9_.-]+:[a-z0-9_/.-]+$|^[a-z0-9_/.-]+$")
    }
}
