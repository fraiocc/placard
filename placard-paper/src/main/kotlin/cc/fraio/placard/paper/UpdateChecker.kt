package cc.fraio.placard.paper

import cc.fraio.placard.core.scheduler.Scheduler
import com.google.gson.JsonParser
import net.kyori.adventure.text.event.ClickEvent
import org.bukkit.entity.Player
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.logging.Logger

class UpdateChecker(
    private val currentVersion: String,
    private val scheduler: Scheduler,
    private val logger: Logger,
    private val messages: Messages,
    private val debugEnabled: () -> Boolean,
) {
    @Volatile
    var latestVersion: String? = null
        private set

    fun checkAsync() {
        scheduler.runAsync {
            runCatching { fetchLatestRelease() }
                .onSuccess { latest ->
                    if (latest != null && isNewer(latest, currentVersion)) {
                        latestVersion = latest
                        logger.info("A new version of Placard is available: $latest (current: $currentVersion)")
                        logger.info("Download: $DOWNLOAD_URL")
                    }
                }
                .onFailure { err ->
                    if (debugEnabled()) {
                        logger.warning("Update check failed: ${err.message}")
                    }
                }
        }
    }

    fun notifyIfOutdated(player: Player) {
        val latest = latestVersion ?: return
        if (!player.isOp && !player.hasPermission("placard.command.reload")) return
        scheduler.runPlayer(player.uniqueId) {
            if (!player.isOnline) return@runPlayer
            val download = messages.get("update.download").clickEvent(ClickEvent.openUrl(DOWNLOAD_URL))
            player.sendMessage(
                messages.get("update.available", "latest" to latest, "current" to currentVersion).append(download),
            )
        }
    }

    private fun fetchLatestRelease(): String? {
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build()
            .use { client ->
                fetchFromModrinth(client)?.let { return it }
                return fetchFromGitHub(client)
            }
    }

    private fun fetchFromModrinth(client: HttpClient): String? {
        val request = HttpRequest.newBuilder()
            .uri(URI.create(MODRINTH_API_URL))
            .timeout(Duration.ofSeconds(5))
            .header("User-Agent", "Placard/$currentVersion (https://fraio.cc)")
            .GET()
            .build()
        val response = runCatching { client.send(request, HttpResponse.BodyHandlers.ofString()) }.getOrNull() ?: return null
        if (response.statusCode() != 200) return null

        val parsed = runCatching { JsonParser.parseString(response.body()) }.getOrNull() ?: return null
        if (!parsed.isJsonArray) return null
        val array = parsed.asJsonArray
        var best: String? = null
        for (element in array) {
            if (!element.isJsonObject) continue
            val obj = element.asJsonObject
            val typeEl = obj.get("version_type") ?: continue
            if (!typeEl.isJsonPrimitive || !typeEl.asString.equals("release", ignoreCase = true)) continue
            val verEl = obj.get("version_number") ?: continue
            if (!verEl.isJsonPrimitive) continue
            val ver = verEl.asString
            if (best == null || isNewer(ver, best)) {
                best = ver
            }
        }
        return best
    }

    private fun fetchFromGitHub(client: HttpClient): String? {
        val request = HttpRequest.newBuilder()
            .uri(URI.create(GITHUB_API_URL))
            .timeout(Duration.ofSeconds(5))
            .header("User-Agent", "Placard/$currentVersion (https://fraio.cc)")
            .header("Accept", "application/vnd.github+json")
            .GET()
            .build()
        val response = runCatching { client.send(request, HttpResponse.BodyHandlers.ofString()) }.getOrNull() ?: return null
        if (response.statusCode() != 200) return null
        val parsed = runCatching { JsonParser.parseString(response.body()) }.getOrNull() ?: return null
        if (!parsed.isJsonObject) return null
        val tagEl = parsed.asJsonObject.get("tag_name") ?: return null
        if (!tagEl.isJsonPrimitive) return null
        return tagEl.asString.trim().trimStart('v', 'V').takeIf { it.isNotEmpty() }
    }

    companion object {
        private const val MODRINTH_API_URL = "https://api.modrinth.com/v2/project/placard/version"
        private const val GITHUB_API_URL = "https://api.github.com/repos/fraiocc/placard/releases/latest"
        private const val DOWNLOAD_URL = "https://github.com/fraiocc/placard/releases/latest"

        internal fun isNewer(candidate: String, current: String): Boolean {
            val candParts = parseSemver(candidate)
            val currParts = parseSemver(current)
            val maxLen = maxOf(candParts.size, currParts.size)
            for (i in 0 until maxLen) {
                val c = candParts.getOrElse(i) { 0 }
                val cur = currParts.getOrElse(i) { 0 }
                if (c != cur) return c > cur
            }
            return current.contains('-') && !candidate.contains('-')
        }

        private fun parseSemver(raw: String): List<Int> =
            raw.trim()
                .trimStart('v', 'V')
                .substringBefore('-')
                .substringBefore('+')
                .split('.')
                .map { it.toIntOrNull() ?: 0 }
    }
}
