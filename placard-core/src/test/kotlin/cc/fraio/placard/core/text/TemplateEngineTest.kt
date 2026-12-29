package cc.fraio.placard.core.text

import cc.fraio.placard.api.placeholder.PlaceholderProvider
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity
import cc.fraio.placard.api.text.IconDefinition
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.condition.ConditionRegistryImpl
import cc.fraio.placard.core.placeholder.PlaceholderRegistryImpl
import cc.fraio.placard.core.scheduler.ScheduledTask
import cc.fraio.placard.core.scheduler.Scheduler
import cc.fraio.placard.core.viewer.ViewerSessionImpl
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.ObjectComponent
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.`object`.PlayerHeadObjectContents
import net.kyori.adventure.text.`object`.SpriteObjectContents
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.logging.Logger

class TemplateEngineTest {
    private val noopScheduler = object : Scheduler {
        override fun runPlayer(uuid: UUID, task: () -> Unit) = task()
        override fun runGlobal(task: () -> Unit) = task()
        override fun runAt(world: String, x: Double, y: Double, z: Double, task: () -> Unit) = task()
        override fun runAsync(task: () -> Unit) = task()
        override fun runPlayerTimer(uuid: UUID, delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask =
            object : ScheduledTask {
                override fun cancel() {}
                override val isCancelled: Boolean = false
            }
        override fun runGlobalTimer(delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask =
            object : ScheduledTask {
                override fun cancel() {}
                override val isCancelled: Boolean = false
            }
    }

    private fun newEngine(
        levelValue: String = "10",
        skinBackend: SkinLookupBackend? = null,
        allViewers: () -> Collection<ViewerSession> = { emptyList() },
    ): TemplateEngine {
        val icons = IconRegistryImpl(Logger.getAnonymousLogger())
        icons.register(IconDefinition.Sprite("coin", "minecraft:items", "minecraft:item/gold_nugget", "[C]"))
        icons.register(IconDefinition.Head("steve", "Steve", true, "[H]"))
        icons.register(IconDefinition.Head("async_head", "Notch", true, "[N]"))

        val anims = AnimationRegistryImpl()
        anims.register(FrameAnimation("spin", 5, listOf("A", "B")))

        val placeholders = PlaceholderRegistryImpl()
        placeholders.register(object : PlaceholderProvider {
            override val id: String = "player_name"
            override val affinity: ThreadAffinity = ThreadAffinity.ANY
            override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue =
                PlaceholderValue(viewer.name)
        })
        placeholders.register(object : PlaceholderProvider {
            override val id: String = "evil"
            override val affinity: ThreadAffinity = ThreadAffinity.ANY
            override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue =
                PlaceholderValue("<red>injected</red>")
        })
        placeholders.register(object : PlaceholderProvider {
            override val id: String = "level"
            override val affinity: ThreadAffinity = ThreadAffinity.ANY
            override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue =
                PlaceholderValue(levelValue)
        })

        val conditions = ConditionRegistryImpl(
            placeholders = placeholders,
            permissionChecker = { _, perm -> perm == "placard.vip" },
            worldResolver = { "world" },
        )

        val skinResolver = SkinResolver(noopScheduler, skinBackend)
        skinResolver.putCached("Steve", SkinProfile("Steve", UUID.randomUUID(), null))

        return TemplateEngine(
            icons = icons,
            animations = anims,
            placeholders = placeholders,
            conditions = conditions,
            skinResolver = skinResolver,
            allViewers = allViewers,
        )
    }

    private fun viewer(supportsObjects: Boolean): ViewerSessionImpl =
        ViewerSessionImpl(
            uuid = UUID.randomUUID(),
            name = "Alex",
            capabilities = ViewerCapabilities(
                protocolVersion = if (supportsObjects) 773 else 767,
                supportsObjectComponents = supportsObjects,
                supportsDisplayEntities = true,
                supportsNumberFormat = true,
                supportsListOrder = true,
                supportsNameTagDistanceAttribute = false,
            ),
        )

    @Test
    fun `escapes minimessage injection from placeholders by default`() {
        val engine = newEngine()
        val rendered = engine.compile("Say: <ph:evil>").render(RenderContext(viewer(true), 0L))
        val plain = flattenText(rendered)
        assertEquals("Say: <red>injected</red>", plain)
    }

    @Test
    fun `renders sprite and head object components when supported`() {
        val engine = newEngine()
        val spriteComp = engine.compile("<icon:coin>").render(RenderContext(viewer(true), 0L))
        val headComp = engine.compile("<icon:steve>").render(RenderContext(viewer(true), 0L))

        assertTrue(containsObject(spriteComp, SpriteObjectContents::class.java))
        assertTrue(containsObject(headComp, PlayerHeadObjectContents::class.java))
    }

    @Test
    fun `renders fallback on old clients`() {
        val engine = newEngine()
        val v = viewer(false)
        val spriteComp = engine.compile("<icon:coin> <fallback>OLD</fallback>").render(RenderContext(v, 0L))
        val plain = flattenText(spriteComp)
        assertEquals("[C] OLD", plain)
    }

    @Test
    fun `hides fallback tag on modern clients`() {
        val engine = newEngine()
        val v = viewer(true)
        val comp = engine.compile("Hi<fallback>OLD</fallback>").render(RenderContext(v, 0L))
        val plain = flattenText(comp)
        assertEquals("Hi", plain)
    }

    @Test
    fun `renders animation frame and conditional section`() {
        val engine = newEngine()
        val v = viewer(true)
        val template = engine.compile("<anim:spin> <cond:permission:placard.vip>VIP</cond><cond:permission:placard.admin>ADM</cond>")
        val tick0 = flattenText(template.render(RenderContext(v, 0L)))
        val tick5 = flattenText(template.render(RenderContext(v, 5L)))

        assertEquals("A VIP", tick0)
        assertEquals("B VIP", tick5)
        assertFalse(template.isStatic)
    }

    @Test
    fun `converts legacy hex and color codes and percent placeholders`() {
        val engine = newEngine()
        val v = viewer(true)
        val rendered = engine.compile("&f&#C9B28AOyuncu: &7%player_name%").render(RenderContext(v, 0L))
        assertEquals("Oyuncu: Alex", flattenText(rendered))
    }

    @Test
    fun `evaluates unquoted and quoted comparison operators in cond tags`() {
        val v = viewer(true)

        val high = newEngine(levelValue = "10")
        assertEquals("Pro", flattenText(high.compile("<cond:placeholder:level>=10>Pro</cond>").render(RenderContext(v, 0L))))
        assertEquals("Mid", flattenText(high.compile("<cond:placeholder:level>5>Mid</cond>").render(RenderContext(v, 0L))))
        assertEquals("Pro", flattenText(high.compile("<cond:'placeholder:level>=10'>Pro</cond>").render(RenderContext(v, 0L))))
        assertEquals("Mid", flattenText(high.compile("<cond:\"placeholder:level>5\">Mid</cond>").render(RenderContext(v, 0L))))
        assertEquals(
            "Range",
            flattenText(high.compile("<cond:placeholder:level>5 and placeholder:level<=10><red>Range</red></cond>").render(RenderContext(v, 0L))),
        )

        val low = newEngine(levelValue = "5")
        assertEquals("", flattenText(low.compile("<cond:placeholder:level>=10>Pro</cond>").render(RenderContext(v, 0L))))
        assertEquals("", flattenText(low.compile("<cond:placeholder:level>5>Mid</cond>").render(RenderContext(v, 0L))))
    }

    @Test
    fun `marks all viewers dirty when async head skin resolves`() {
        val viewerA = viewer(true)
        val viewerB = viewer(true)
        val backend = object : SkinLookupBackend {
            override fun lookupByName(name: String): SkinProfile = SkinProfile(name, UUID.randomUUID(), "tex")
            override fun lookupByUuid(uuid: UUID): SkinProfile? = null
        }
        val engine = newEngine(skinBackend = backend, allViewers = { listOf(viewerA, viewerB) })

        engine.compile("<icon:async_head>").render(RenderContext(viewerA, 0L))

        assertTrue(viewerA.consumeDirty("tablist"))
        assertTrue(viewerB.consumeDirty("tablist"))
    }

    @Test
    fun `renders scroll and anim_gradient tags dynamically across ticks`() {
        val engine = newEngine()
        val v = viewer(true)

        val scrollTpl = engine.compile("<scroll:6:2:2>PLACARD SERVER</scroll>")
        val s0 = flattenText(scrollTpl.render(RenderContext(v, 0L)))
        val s1 = flattenText(scrollTpl.render(RenderContext(v, 2L)))
        assertEquals("PLACAR", s0)
        assertEquals("LACARD", s1)

        val gradTpl = engine.compile("<anim_gradient:#ff0000:#0000ff:20>HELLO</anim_gradient>")
        val g0 = gradTpl.render(RenderContext(v, 0L))
        val g1 = gradTpl.render(RenderContext(v, 10L))
        assertEquals("HELLO", flattenText(g0))
        assertEquals("HELLO", flattenText(g1))
        assertTrue(g0 != g1, "Animated gradient should shift colors across ticks")
    }

    @Test
    fun `cond body with angle bracket or paren is not misparsed and anim_gradient preserves bold`() {
        val engine = newEngine()
        val v = viewer(true)

        val condArrow = flattenText(engine.compile("<cond:permission:placard.vip>-></cond>").render(RenderContext(v, 0L)))
        val condParen = flattenText(engine.compile("<cond:permission:placard.vip>VIP)</cond>").render(RenderContext(v, 0L)))
        assertEquals("->", condArrow)
        assertEquals("VIP)", condParen)

        val boldGrad = engine.compile("<anim_gradient:#ff0000:#0000ff:20><bold>HI</bold></anim_gradient>").render(RenderContext(v, 0L))
        assertEquals("HI", flattenText(boldGrad))
        assertTrue(
            boldGrad.children().all { it.hasDecoration(net.kyori.adventure.text.format.TextDecoration.BOLD) },
            "Nested bold decoration should be preserved inside anim_gradient",
        )
    }

    @Test
    fun `untrusted legacy placeholders escape MiniMessage while ph_raw parses both`() {
        val placeholders = PlaceholderRegistryImpl()
        placeholders.register(object : PlaceholderProvider {
            override val id: String = "mixed"
            override val affinity: ThreadAffinity = ThreadAffinity.ANY
            override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue =
                PlaceholderValue("&a<bold>VIP</bold>")
        })
        val engine = TemplateEngine(
            icons = IconRegistryImpl(Logger.getAnonymousLogger()),
            animations = AnimationRegistryImpl(),
            placeholders = placeholders,
            conditions = ConditionRegistryImpl(
                placeholders = placeholders,
                permissionChecker = { _, _ -> false },
                worldResolver = { "world" },
            ),
            skinResolver = SkinResolver(noopScheduler, null),
        )
        val v = viewer(true)

        val safe = engine.compile("<ph:mixed>").render(RenderContext(v, 0L))
        assertEquals("<bold>VIP</bold>", flattenText(safe))

        val raw = engine.compile("<ph_raw:mixed>").render(RenderContext(v, 0L))
        assertEquals("VIP", flattenText(raw))

        engine.legacyAmpersandSupport = false
        engine.clearCache()
        val disabledLegacy = engine.compile("<ph:mixed>").render(RenderContext(v, 0L))
        assertEquals("&a<bold>VIP</bold>", flattenText(disabledLegacy))
    }

    @Test
    fun `uppercase PH tags are tracked per viewer in memoization`() {
        val placeholders = PlaceholderRegistryImpl()
        placeholders.register(object : PlaceholderProvider {
            override val id: String = "online"
            override val affinity: ThreadAffinity = ThreadAffinity.ANY
            override val perViewer: Boolean = false
            override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue = PlaceholderValue("5")
        })
        placeholders.register(object : PlaceholderProvider {
            override val id: String = "player_name"
            override val affinity: ThreadAffinity = ThreadAffinity.ANY
            override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue = PlaceholderValue(viewer.name)
        })
        val engine = TemplateEngine(
            icons = IconRegistryImpl(Logger.getAnonymousLogger()),
            animations = AnimationRegistryImpl(),
            placeholders = placeholders,
            conditions = ConditionRegistryImpl(
                placeholders = placeholders,
                permissionChecker = { _, _ -> false },
                worldResolver = { "world" },
            ),
            skinResolver = SkinResolver(noopScheduler, null),
        )
        val caps = viewer(true).capabilities
        val alice = ViewerSessionImpl(UUID.randomUUID(), "Alice", caps)
        val bob = ViewerSessionImpl(UUID.randomUUID(), "Bob", caps)

        val tpl = engine.compile("<ph:online> <PH:player_name>")
        assertEquals("5 Alice", flattenText(tpl.render(RenderContext(alice, 1L))))
        assertEquals("5 Bob", flattenText(tpl.render(RenderContext(bob, 1L))))
    }

    private fun flattenText(component: Component): String {
        val sb = StringBuilder()
        if (component is TextComponent) sb.append(component.content())
        for (child in component.children()) sb.append(flattenText(child))
        return sb.toString()
    }

    private fun <T> containsObject(component: Component, type: Class<T>): Boolean {
        if (component is ObjectComponent && type.isInstance(component.contents())) return true
        return component.children().any { containsObject(it, type) }
    }
}
