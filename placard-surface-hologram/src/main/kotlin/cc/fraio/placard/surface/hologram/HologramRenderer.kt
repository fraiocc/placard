package cc.fraio.placard.surface.hologram

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.HologramLocation
import cc.fraio.placard.api.hologram.HologramStyle
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.BillboardMode
import cc.fraio.placard.core.packet.DisplayKind
import cc.fraio.placard.core.packet.DisplayMetadata
import cc.fraio.placard.core.packet.TextAlignment
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import java.util.concurrent.ConcurrentHashMap

internal class HologramRenderer(
    private val engine: PlacardEngine,
) {
    private val compiledCache = ConcurrentHashMap<List<String>, CompiledHologramLines>()
    private val parsedLinesCache = ConcurrentHashMap<List<String>, ParsedHologramLines>()

    @Volatile
    private var cacheGeneration: Long = 0L

    fun generation(): Long = cacheGeneration

    fun clearCaches() {
        cacheGeneration++
        compiledCache.clear()
        parsedLinesCache.clear()
    }

    fun compiled(rawLines: List<String>): CompiledHologramLines {
        val gen = cacheGeneration
        compiledCache[rawLines]?.takeIf { it.generation == gen }?.let { return it }
        if (compiledCache.size >= 512) compiledCache.clear()
        val templates = Array(rawLines.size) { engine.templates.compile(rawLines[it]) }
        val allStatic = templates.all { it.isStatic }
        val entry = CompiledHologramLines(templates, allStatic, gen)
        return compiledCache.putIfAbsent(rawLines, entry) ?: entry
    }

    fun renderInitial(
        rawLines: List<String>,
        ctx: RenderContext,
    ): InitialHologramRender {
        if (rawLines.isEmpty()) {
            return InitialHologramRender(Component.empty(), null, emptyArray())
        }
        val compiledEntry = compiled(rawLines)
        if (compiledEntry.allStatic) {
            val cached = compiledEntry.staticComponent
            if (cached != null) {
                return InitialHologramRender(cached, compiledEntry, emptyArray())
            }
            val joined = joinRendered(compiledEntry.templates, ctx, null)
            compiledEntry.staticComponent = joined
            return InitialHologramRender(joined, compiledEntry, emptyArray())
        }
        val parts = arrayOfNulls<Component>(compiledEntry.templates.size)
        val joined = joinRendered(compiledEntry.templates, ctx, parts)
        return InitialHologramRender(joined, compiledEntry, parts)
    }

    private fun joinRendered(
        templates: Array<Template>,
        ctx: RenderContext,
        partsOut: Array<Component?>?,
    ): Component {
        if (templates.size == 1) {
            val rendered = templates[0].render(ctx)
            if (partsOut != null) partsOut[0] = rendered
            return rendered
        }
        val components = ArrayList<Component>(templates.size)
        for (i in templates.indices) {
            val rendered = templates[i].render(ctx)
            if (partsOut != null) partsOut[i] = rendered
            components.add(rendered)
        }
        return Component.join(JoinConfiguration.newlines(), components)
    }

    fun renderLines(
        rawLines: List<String>,
        ctx: RenderContext,
        existing: SpawnedHologram?,
    ): Component {
        if (rawLines.isEmpty()) return Component.empty()
        val gen = cacheGeneration
        if (existing == null) {
            val compiled = compiled(rawLines).templates
            if (compiled.size == 1) return compiled[0].render(ctx)
            val components = ArrayList<Component>(compiled.size)
            for (template in compiled) {
                components.add(template.render(ctx))
            }
            return Component.join(JoinConfiguration.newlines(), components)
        }
        val currentCompiled = existing.compiled
        if (currentCompiled != null && currentCompiled.generation == gen && existing.lastRawLines === rawLines && currentCompiled.allStatic) {
            return existing.lastText
        }
        val activeCompiled = if (currentCompiled != null && currentCompiled.generation == gen &&
            (existing.lastRawLines === rawLines || existing.lastRawLines == rawLines)
        ) {
            currentCompiled
        } else {
            val fresh = compiled(rawLines)
            existing.lastRawLines = rawLines
            existing.compiled = fresh
            if (fresh.allStatic) {
                existing.lastLineComponents = emptyArray()
            } else if (existing.lastLineComponents.size != rawLines.size) {
                existing.lastLineComponents = arrayOfNulls(rawLines.size)
            } else {
                existing.lastLineComponents.fill(null)
            }
            fresh
        }
        if (activeCompiled.allStatic) {
            val cached = activeCompiled.staticComponent
            if (cached != null) return cached
            val joined = joinRendered(activeCompiled.templates, ctx, null)
            activeCompiled.staticComponent = joined
            return joined
        }
        val compiled = activeCompiled.templates
        val lastParts = existing.lastLineComponents
        if (compiled.size == 1) {
            val rendered = compiled[0].render(ctx)
            if (lastParts[0] === rendered || lastParts[0] == rendered) return existing.lastText
            lastParts[0] = rendered
            return rendered
        }
        var changed = false
        for (i in compiled.indices) {
            val rendered = compiled[i].render(ctx)
            if (lastParts[i] !== rendered && lastParts[i] != rendered) {
                lastParts[i] = rendered
                changed = true
            }
        }
        if (!changed) return existing.lastText
        val list = ArrayList<Component>(compiled.size)
        for (i in compiled.indices) {
            list.add(lastParts[i] ?: Component.empty())
        }
        return Component.join(JoinConfiguration.newlines(), list)
    }

    fun buildMetadata(text: Component, style: HologramStyle, viewDistance: Double = 48.0) = DisplayMetadata.textDisplay(
        text = text,
        billboard = parseBillboard(style.billboard),
        translationX = style.translationX,
        translationY = style.translationY,
        translationZ = style.translationZ,
        scaleX = style.scaleX,
        scaleY = style.scaleY,
        scaleZ = style.scaleZ,
        lineWidth = style.lineWidth,
        backgroundColor = style.backgroundColor,
        textOpacity = style.textOpacity.coerceIn(0, 255).toByte(),
        shadow = style.shadow,
        seeThrough = style.seeThrough,
        defaultBackground = style.defaultBackground,
        alignment = parseAlignment(style.alignment),
        viewRange = if (viewDistance.isFinite() && viewDistance > 64.0) (viewDistance / 64.0).toFloat() else 1.0f,
    )

    fun parseBillboard(raw: String): BillboardMode = when {
        raw.equals("CENTER", ignoreCase = true) -> BillboardMode.CENTER
        raw.equals("FIXED", ignoreCase = true) -> BillboardMode.FIXED
        raw.equals("VERTICAL", ignoreCase = true) -> BillboardMode.VERTICAL
        raw.equals("HORIZONTAL", ignoreCase = true) -> BillboardMode.HORIZONTAL
        else -> BillboardMode.CENTER
    }

    private fun parseAlignment(raw: String): TextAlignment = when {
        raw.equals("CENTER", ignoreCase = true) -> TextAlignment.CENTER
        raw.equals("LEFT", ignoreCase = true) -> TextAlignment.LEFT
        raw.equals("RIGHT", ignoreCase = true) -> TextAlignment.RIGHT
        else -> TextAlignment.CENTER
    }

    fun interactionWidth(def: HologramDefinition): Float =
        1.5f * def.style.scaleX.coerceAtLeast(0.1f)

    fun interactionHeight(def: HologramDefinition): Float {
        val lineCount = if (def.pages.isNotEmpty()) {
            def.pages.maxOfOrNull { it.lines.size } ?: 1
        } else {
            def.lines.size
        }
        return (0.35f * lineCount.coerceAtLeast(1)) * def.style.scaleY.coerceAtLeast(0.1f)
    }

    fun parseLines(rawLines: List<String>): ParsedHologramLines {
        parsedLinesCache[rawLines]?.let { return it }
        if (parsedLinesCache.size >= 512) parsedLinesCache.clear()
        var hasTag = false
        for (i in rawLines.indices) {
            val l = rawLines[i]
            if (l.contains("[item:", ignoreCase = true) || l.contains("[block:", ignoreCase = true)) {
                hasTag = true
                break
            }
        }
        if (!hasTag) {
            val plain = ParsedHologramLines(rawLines, emptyList())
            return parsedLinesCache.putIfAbsent(rawLines, plain) ?: plain
        }

        val textLines = ArrayList<String>(rawLines.size)
        val attachments = ArrayList<DisplayAttachmentSpec>(2)
        val total = rawLines.size
        for (i in rawLines.indices) {
            val raw = rawLines[i]
            val match = DISPLAY_TAG_REGEX.find(raw)
            if (match == null) {
                textLines.add(raw)
                continue
            }
            val kind = if (match.groupValues[1].equals("item", ignoreCase = true)) DisplayKind.ITEM else DisplayKind.BLOCK
            val body = match.groupValues[2].trim()
            val tokens = body.split(WHITESPACE_REGEX)
            val key = tokens.firstOrNull()?.takeIf { it.isNotEmpty() }
            if (key == null) {
                textLines.add(raw)
                continue
            }
            var scale = if (kind == DisplayKind.ITEM) 0.75f else 0.55f
            var spin = true
            for (t in 1 until tokens.size) {
                val tok = tokens[t]
                when {
                    tok.startsWith("scale=", ignoreCase = true) ->
                        tok.substring(6).toFloatOrNull()?.takeIf { it.isFinite() }?.let { scale = it.coerceIn(0.1f, 8.0f) }
                    tok.startsWith("spin=", ignoreCase = true) ->
                        spin = tok.substring(5).equals("true", ignoreCase = true)
                }
            }
            val remaining = raw.removeRange(match.range).trim()
            val yOffset = (total - 1 - i) * 0.28f + 0.35f
            val xOffset = if (remaining.isNotEmpty()) -0.55f * scale else 0f
            attachments.add(DisplayAttachmentSpec(kind, key, scale, spin, xOffset, yOffset))
            textLines.add(remaining)
        }
        val parsed = ParsedHologramLines(textLines, attachments)
        return parsedLinesCache.putIfAbsent(rawLines, parsed) ?: parsed
    }

    fun buildAttachmentMetadata(
        spec: DisplayAttachmentSpec,
        style: HologramStyle,
        viewDistance: Double,
        rotYRadians: Float = 0f,
        resetInterpolation: Boolean = false,
    ) = when (spec.kind) {
        DisplayKind.ITEM -> DisplayMetadata.itemDisplay(
            itemKey = spec.key,
            billboard = if (spec.spin) BillboardMode.FIXED else parseBillboard(style.billboard),
            translationX = style.translationX + spec.xOffset,
            translationY = style.translationY + spec.yOffset,
            translationZ = style.translationZ,
            scaleX = spec.scale * style.scaleX,
            scaleY = spec.scale * style.scaleY,
            scaleZ = spec.scale * style.scaleZ,
            rotYRadians = rotYRadians,
            viewRange = if (viewDistance.isFinite() && viewDistance > 64.0) (viewDistance / 64.0).toFloat() else 1.0f,
            emitRotation = spec.spin,
            resetInterpolation = resetInterpolation,
        )
        DisplayKind.BLOCK -> {
            val sx = spec.scale * style.scaleX
            val sy = spec.scale * style.scaleY
            val sz = spec.scale * style.scaleZ
            val (tx, tz) = DisplayMetadata.centeredBlockTranslation(
                baseX = style.translationX + spec.xOffset,
                baseZ = style.translationZ,
                halfScaleX = sx * 0.5f,
                halfScaleZ = sz * 0.5f,
                rotYRadians = rotYRadians,
            )
            DisplayMetadata.blockDisplay(
                blockKey = spec.key,
                billboard = BillboardMode.FIXED,
                translationX = tx,
                translationY = style.translationY + spec.yOffset,
                translationZ = tz,
                scaleX = sx,
                scaleY = sy,
                scaleZ = sz,
                rotYRadians = rotYRadians,
                viewRange = if (viewDistance.isFinite() && viewDistance > 64.0) (viewDistance / 64.0).toFloat() else 1.0f,
                emitRotation = spec.spin,
                resetInterpolation = resetInterpolation,
            )
        }
        DisplayKind.TEXT -> emptyList()
    }

    fun parseClickAction(raw: String): Pair<String, String>? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("[")) return null
        val close = trimmed.indexOf(']')
        if (close <= 1) return null
        val actionId = trimmed.substring(1, close).trim().lowercase()
        if (actionId.isEmpty()) return null
        val payload = trimmed.substring(close + 1).trim()
        return actionId to payload
    }
}

internal class CompiledHologramLines(
    val templates: Array<Template>,
    val allStatic: Boolean,
    val generation: Long,
    @Volatile var staticComponent: Component? = null,
)

internal class InitialHologramRender(
    val text: Component,
    val compiled: CompiledHologramLines?,
    val lineComponents: Array<Component?>,
)

internal class SpawnedHologram(
    val displayEntityId: Int,
    var interactionEntityId: Int?,
    var lastText: Component,
    var lastLocation: HologramLocation,
    var lastStyle: HologramStyle,
    var lastViewDistance: Double = 48.0,
    var lastRawLines: List<String> = emptyList(),
    var compiled: CompiledHologramLines? = null,
    var lastLineComponents: Array<Component?> = emptyArray(),
    var lastInteractionWidth: Float = 0f,
    var lastInteractionHeight: Float = 0f,
    var lastInteractionTx: Float = 0f,
    var lastInteractionTy: Float = 0f,
    var lastInteractionTz: Float = 0f,
    var attachmentEntityIds: IntArray = IntArray(0),
    var attachmentSpecs: List<DisplayAttachmentSpec> = emptyList(),
    var lastSpinTick: Long = -1L,
    var lastParsedSourceLines: List<String>? = null,
    var lastParsedLines: ParsedHologramLines? = null,
    var cachedHoverSourceStyle: HologramStyle? = null,
    var cachedHoverScale: Float = 1.0f,
    var cachedHoverStyle: HologramStyle? = null,
    var cachedPageIndex: Int = -1,
    var cachedPageTotal: Int = -1,
    var cachedPageRaw: List<String>? = null,
    var cachedPageLines: List<String>? = null,
)

internal data class DisplayAttachmentSpec(
    val kind: DisplayKind,
    val key: String,
    val scale: Float,
    val spin: Boolean,
    val xOffset: Float,
    val yOffset: Float,
)

internal class ParsedHologramLines(
    val textLines: List<String>,
    val attachments: List<DisplayAttachmentSpec>,
)

private val DISPLAY_TAG_REGEX = Regex("\\[(item|block):([^\\]]+)]", RegexOption.IGNORE_CASE)
private val WHITESPACE_REGEX = Regex("\\s+")
