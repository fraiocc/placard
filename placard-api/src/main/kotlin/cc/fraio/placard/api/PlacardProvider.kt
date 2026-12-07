package cc.fraio.placard.api

import java.util.concurrent.atomic.AtomicReference

/**
 * Static accessor for the active [Placard] runtime instance.
 * Plugins may also obtain [Placard] via Bukkit's `ServicesManager`.
 */
object PlacardProvider {
    private val instance = AtomicReference<Placard?>(null)

    @JvmStatic
    fun get(): Placard =
        instance.get() ?: throw IllegalStateException("Placard is not loaded yet.")

    @JvmStatic
    fun getOrNull(): Placard? = instance.get()

    @JvmStatic
    fun isLoaded(): Boolean = instance.get() != null

    @JvmStatic
    fun register(placard: Placard) {
        instance.set(placard)
    }

    @JvmStatic
    fun unregister(placard: Placard) {
        instance.compareAndSet(placard, null)
    }
}
