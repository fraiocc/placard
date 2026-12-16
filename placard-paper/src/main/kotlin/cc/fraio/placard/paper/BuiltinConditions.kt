package cc.fraio.placard.paper

import cc.fraio.placard.api.condition.Condition
import cc.fraio.placard.api.condition.ConditionRegistry
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.surface.nametag.TargetPlayerState
import java.util.UUID

object BuiltinConditions {
    fun registerAll(
        registry: ConditionRegistry,
        snapshotLookup: (UUID) -> TargetPlayerState?,
        rankLookup: (UUID) -> PlayerRankSnapshot? = { null },
        permissionChecker: (ViewerSession, String) -> Boolean = { _, _ -> false },
        serverNameLookup: () -> String? = { null },
    ) {
        registry.register("sneaking") {
            Condition { viewer -> snapshotLookup(viewer.uuid)?.sneaking == true }
        }
        registry.register("invisible") {
            Condition { viewer -> snapshotLookup(viewer.uuid)?.invisible == true }
        }
        registry.register("spectator") {
            Condition { viewer -> snapshotLookup(viewer.uuid)?.spectator == true }
        }
        registry.register("gamemode") { raw ->
            val modes = raw.split(',').mapNotNull { it.trim().uppercase().takeIf(String::isNotEmpty) }.toSet()
            if (modes.isEmpty()) Condition { false }
            else Condition { viewer -> snapshotLookup(viewer.uuid)?.gameMode in modes }
        }
        registry.register("y") { raw -> parseCoordinateCondition(raw, snapshotLookup) { it.y } }
        registry.register("altitude") { raw -> parseCoordinateCondition(raw, snapshotLookup) { it.y } }
        registry.register("region") { raw -> parseRegionCondition(raw, snapshotLookup) }
        registry.register("distance") { raw -> parseDistanceCondition(raw, snapshotLookup) }
        registry.register("group") { raw -> parseGroupCondition(raw, primaryOnly = true, rankLookup, permissionChecker) }
        registry.register("in_group") { raw -> parseGroupCondition(raw, primaryOnly = false, rankLookup, permissionChecker) }
        registry.register("weight") { raw -> parseWeightCondition(raw, rankLookup) }
        registry.register("meta") { raw -> parseMetaCondition(raw, rankLookup) }
        registry.register("server") { raw ->
            val servers = raw.split(',').mapNotNull { it.trim().lowercase().takeIf(String::isNotEmpty) }.toSet()
            if (servers.isEmpty()) Condition { false }
            else Condition {
                val current = serverNameLookup()?.lowercase() ?: return@Condition false
                current in servers
            }
        }
    }

    private fun parseGroupCondition(
        raw: String,
        primaryOnly: Boolean,
        rankLookup: (UUID) -> PlayerRankSnapshot?,
        permissionChecker: (ViewerSession, String) -> Boolean,
    ): Condition {
        val groups = raw.split(',').mapNotNull { it.trim().lowercase().takeIf(String::isNotEmpty) }.toSet()
        if (groups.isEmpty()) return Condition { false }
        val permNodes = groups.map { "group.$it" }
        return Condition { viewer ->
            val rank = rankLookup(viewer.uuid)
            if (rank != null) {
                if (primaryOnly) {
                    rank.primaryGroup in groups
                } else {
                    rank.primaryGroup in groups || rank.inheritedGroups.any { it in groups }
                }
            } else {
                permNodes.any { permissionChecker(viewer, it) }
            }
        }
    }

    private fun parseWeightCondition(
        raw: String,
        rankLookup: (UUID) -> PlayerRankSnapshot?,
    ): Condition {
        val trimmed = raw.trim()
        val rangeIdx = trimmed.indexOf("..")
        if (rangeIdx > 0) {
            val a = trimmed.substring(0, rangeIdx).trim().toIntOrNull() ?: return Condition { false }
            val b = trimmed.substring(rangeIdx + 2).trim().toIntOrNull() ?: return Condition { false }
            val min = minOf(a, b)
            val max = maxOf(a, b)
            return Condition { viewer ->
                val w = rankLookup(viewer.uuid)?.weight ?: 0
                w in min..max
            }
        }
        val ops = arrayOf(">=", "<=", "!=", "==", ">", "<")
        for (op in ops) {
            if (trimmed.startsWith(op)) {
                val target = trimmed.substring(op.length).trim().toIntOrNull() ?: return Condition { false }
                return Condition { viewer ->
                    val w = rankLookup(viewer.uuid)?.weight ?: 0
                    when (op) {
                        ">=" -> w >= target
                        "<=" -> w <= target
                        "!=" -> w != target
                        "==" -> w == target
                        ">" -> w > target
                        "<" -> w < target
                        else -> false
                    }
                }
            }
        }
        val exact = trimmed.toIntOrNull() ?: return Condition { false }
        return Condition { viewer -> (rankLookup(viewer.uuid)?.weight ?: 0) == exact }
    }

    private fun parseMetaCondition(
        raw: String,
        rankLookup: (UUID) -> PlayerRankSnapshot?,
    ): Condition {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Condition { false }
        val neqIdx = trimmed.indexOf("!=")
        if (neqIdx > 0) {
            val key = trimmed.substring(0, neqIdx).trim().lowercase()
            val expected = trimmed.substring(neqIdx + 2).trim()
            return Condition { viewer ->
                val actual = rankLookup(viewer.uuid)?.meta?.get(key) ?: return@Condition true
                !actual.equals(expected, ignoreCase = true)
            }
        }
        val eqEqIdx = trimmed.indexOf("==")
        if (eqEqIdx > 0) {
            val key = trimmed.substring(0, eqEqIdx).trim().lowercase()
            val expected = trimmed.substring(eqEqIdx + 2).trim()
            return Condition { viewer ->
                val actual = rankLookup(viewer.uuid)?.meta?.get(key) ?: return@Condition false
                actual.equals(expected, ignoreCase = true)
            }
        }
        val eqIdx = trimmed.indexOf('=')
        if (eqIdx > 0) {
            val key = trimmed.substring(0, eqIdx).trim().lowercase()
            val expected = trimmed.substring(eqIdx + 1).trim()
            return Condition { viewer ->
                val actual = rankLookup(viewer.uuid)?.meta?.get(key) ?: return@Condition false
                actual.equals(expected, ignoreCase = true)
            }
        }
        val key = trimmed.lowercase()
        return Condition { viewer ->
            !rankLookup(viewer.uuid)?.meta?.get(key).isNullOrEmpty()
        }
    }

    private fun parseCoordinateCondition(
        raw: String,
        snapshotLookup: (UUID) -> TargetPlayerState?,
        extractor: (TargetPlayerState) -> Double,
    ): Condition {
        val trimmed = raw.trim()
        val rangeIdx = trimmed.indexOf("..")
        if (rangeIdx > 0) {
            val a = trimmed.substring(0, rangeIdx).trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: return Condition { false }
            val b = trimmed.substring(rangeIdx + 2).trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: return Condition { false }
            val min = minOf(a, b)
            val max = maxOf(a, b)
            return Condition { viewer ->
                val v = snapshotLookup(viewer.uuid)?.let(extractor) ?: return@Condition false
                v in min..max
            }
        }
        val ops = arrayOf(">=", "<=", "!=", "==", ">", "<")
        for (op in ops) {
            if (trimmed.startsWith(op)) {
                val target = trimmed.substring(op.length).trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: return Condition { false }
                return Condition { viewer ->
                    val v = snapshotLookup(viewer.uuid)?.let(extractor) ?: return@Condition false
                    when (op) {
                        ">=" -> v >= target
                        "<=" -> v <= target
                        "!=" -> v != target
                        "==" -> v == target
                        ">" -> v > target
                        "<" -> v < target
                        else -> false
                    }
                }
            }
        }
        val exact = trimmed.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return Condition { false }
        return Condition { viewer ->
            val v = snapshotLookup(viewer.uuid)?.let(extractor) ?: return@Condition false
            v.toInt() == exact.toInt()
        }
    }

    private fun parseRegionCondition(
        raw: String,
        snapshotLookup: (UUID) -> TargetPlayerState?,
    ): Condition {
        val colonIdx = raw.indexOf(':')
        if (colonIdx <= 0) return Condition { false }
        val world = raw.substring(0, colonIdx).trim()
        val bounds = raw.substring(colonIdx + 1).trim().split("..", limit = 2)
        if (bounds.size != 2) return Condition { false }
        val p1 = bounds[0].split(',').mapNotNull { it.trim().toDoubleOrNull()?.takeIf(Double::isFinite) }
        val p2 = bounds[1].split(',').mapNotNull { it.trim().toDoubleOrNull()?.takeIf(Double::isFinite) }
        if (p1.size != 3 || p2.size != 3) return Condition { false }
        val minX = minOf(p1[0], p2[0])
        val maxX = maxOf(p1[0], p2[0])
        val minY = minOf(p1[1], p2[1])
        val maxY = maxOf(p1[1], p2[1])
        val minZ = minOf(p1[2], p2[2])
        val maxZ = maxOf(p1[2], p2[2])
        return Condition { viewer ->
            val snap = snapshotLookup(viewer.uuid) ?: return@Condition false
            snap.world.equals(world, ignoreCase = true) &&
                snap.x in minX..maxX &&
                snap.y in minY..maxY &&
                snap.z in minZ..maxZ
        }
    }

    private fun parseDistanceCondition(
        raw: String,
        snapshotLookup: (UUID) -> TargetPlayerState?,
    ): Condition {
        val parts = raw.split(':')
        if (parts.size != 3) return Condition { false }
        val world = parts[0].trim()
        val coords = parts[1].split(',').mapNotNull { it.trim().toDoubleOrNull()?.takeIf(Double::isFinite) }
        val radius = parts[2].trim().toDoubleOrNull() ?: return Condition { false }
        if (coords.size != 3 || radius < 0.0 || !radius.isFinite()) return Condition { false }
        val cx = coords[0]
        val cy = coords[1]
        val cz = coords[2]
        val radiusSq = radius * radius
        return Condition { viewer ->
            val snap = snapshotLookup(viewer.uuid) ?: return@Condition false
            if (!snap.world.equals(world, ignoreCase = true)) return@Condition false
            val dx = snap.x - cx
            val dy = snap.y - cy
            val dz = snap.z - cz
            dx * dx + dy * dy + dz * dz <= radiusSq
        }
    }
}
