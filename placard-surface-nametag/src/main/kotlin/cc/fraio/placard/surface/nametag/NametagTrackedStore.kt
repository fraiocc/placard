package cc.fraio.placard.surface.nametag

import cc.fraio.placard.core.packet.CollisionRule
import net.kyori.adventure.text.Component
import java.util.UUID

internal class TrackedTarget(
    val entityId: Int,
    val targetUuid: UUID,
) {
    var displayEntityId: Int = -1
    var lastText: Component? = null
    var wasSneaking: Boolean = false
    var offsetX: Float = 0f
    var offsetY: Float = 0f
    var offsetZ: Float = 0f
    var lastAppliedConfig: NametagConfig? = null
    var realPassengers: IntArray? = null
    var hideTeamSent: Boolean = false
    var lastHideCollision: CollisionRule? = null
    var displayTeamSent: Boolean = false
    var lastTeamPrefix: Component? = null
    var lastTeamSuffix: Component? = null
    var lastTeamCollision: CollisionRule? = null
    var targetSlot: NametagRenderCache.TargetRenderSlot? = null

    private var cachedHideTeam: String? = null
    private var cachedDisplayTeam: String? = null

    val hasAttached: Boolean
        get() = displayEntityId != -1

    fun hideTeamName(): String {
        var name = cachedHideTeam
        if (name == null) {
            name = "plcd_h_${entityId.toUInt().toString(16)}"
            cachedHideTeam = name
        }
        return name
    }

    fun displayTeamName(): String {
        var name = cachedDisplayTeam
        if (name == null) {
            name = "plcd_t_${entityId.toUInt().toString(16)}"
            cachedDisplayTeam = name
        }
        return name
    }
}

internal class NametagTrackedStore(initialCapacity: Int = 8) {
    private var keys: IntArray
    private var values: Array<TrackedTarget?>
    private var size: Int = 0
    private var snapshot: Array<TrackedTarget>? = null

    init {
        val cap = tableSizeFor(initialCapacity)
        keys = IntArray(cap)
        values = arrayOfNulls(cap)
    }

    fun isEmpty(): Boolean = size == 0

    fun size(): Int = size

    operator fun get(entityId: Int): TrackedTarget? {
        if (size == 0) return null
        val mask = keys.size - 1
        var idx = mix(entityId) and mask
        while (true) {
            val v = values[idx] ?: return null
            if (keys[idx] == entityId) return v
            idx = (idx + 1) and mask
        }
    }

    fun put(entry: TrackedTarget): TrackedTarget? {
        if (size >= (keys.size * 3) ushr 2) {
            rehash(keys.size shl 1)
        }
        val entityId = entry.entityId
        val mask = keys.size - 1
        var idx = mix(entityId) and mask
        while (true) {
            val existing = values[idx]
            if (existing == null) {
                keys[idx] = entityId
                values[idx] = entry
                size++
                snapshot = null
                return null
            }
            if (keys[idx] == entityId) {
                values[idx] = entry
                snapshot = null
                return existing
            }
            idx = (idx + 1) and mask
        }
    }

    fun remove(entityId: Int): TrackedTarget? {
        if (size == 0) return null
        val mask = keys.size - 1
        var idx = mix(entityId) and mask
        while (true) {
            val v = values[idx] ?: return null
            if (keys[idx] == entityId) {
                values[idx] = null
                size--
                snapshot = null
                var hole = idx
                var curr = (hole + 1) and mask
                while (true) {
                    val moved = values[curr] ?: break
                    val desired = mix(keys[curr]) and mask
                    val distToCurr = (curr - desired) and mask
                    val distToHole = (hole - desired) and mask
                    if (distToHole < distToCurr) {
                        keys[hole] = keys[curr]
                        values[hole] = moved
                        values[curr] = null
                        hole = curr
                    }
                    curr = (curr + 1) and mask
                }
                return v
            }
            idx = (idx + 1) and mask
        }
    }

    fun clear() {
        if (size > 0) {
            values.fill(null)
            size = 0
        }
        snapshot = null
    }

    fun snapshot(): Array<TrackedTarget> {
        val current = snapshot
        if (current != null) return current
        if (size == 0) {
            snapshot = EMPTY_TARGETS
            return EMPTY_TARGETS
        }
        val out = arrayOfNulls<TrackedTarget>(size)
        var w = 0
        for (i in values.indices) {
            val v = values[i] ?: continue
            out[w++] = v
        }
        @Suppress("UNCHECKED_CAST")
        val typed = out as Array<TrackedTarget>
        snapshot = typed
        return typed
    }

    inline fun forEach(action: (TrackedTarget) -> Unit) {
        if (isEmpty()) return
        val arr = rawValues()
        for (i in arr.indices) {
            val v = arr[i] ?: continue
            action(v)
        }
    }

    internal fun rawValues(): Array<TrackedTarget?> = values

    private fun rehash(newCapacity: Int) {
        val oldKeys = keys
        val oldValues = values
        val nextKeys = IntArray(newCapacity)
        val nextValues = arrayOfNulls<TrackedTarget>(newCapacity)
        val mask = newCapacity - 1
        for (i in oldValues.indices) {
            val v = oldValues[i] ?: continue
            val k = oldKeys[i]
            var idx = mix(k) and mask
            while (nextValues[idx] != null) {
                idx = (idx + 1) and mask
            }
            nextKeys[idx] = k
            nextValues[idx] = v
        }
        keys = nextKeys
        values = nextValues
    }

    private companion object {
        val EMPTY_TARGETS = emptyArray<TrackedTarget>()

        fun tableSizeFor(cap: Int): Int {
            var n = cap.coerceAtLeast(8) - 1
            n = n or (n ushr 1)
            n = n or (n ushr 2)
            n = n or (n ushr 4)
            n = n or (n ushr 8)
            n = n or (n ushr 16)
            return n + 1
        }

        fun mix(x: Int): Int {
            val h = x * -1640531527
            return h xor (h ushr 16)
        }
    }
}
