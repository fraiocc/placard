# Placard Developer API & Wiki

`placard-api` is a lightweight, zero-NMS Kotlin/Java API for Paper, Purpur, and Folia (`1.21.11` & `26.x`). Everything exposed through `placard-api` is thread-safe and Folia-aware.

## Table of Contents
1. [Installation & Setup](#installation--setup)
2. [Accessing the `Placard` Service](#accessing-the-placard-service)
3. [Controlling Viewers at Runtime](#controlling-viewers-at-runtime)
4. [Programmatic Holograms](#programmatic-holograms)
5. [Custom Placeholders (Folia-Safe)](#custom-placeholders-folia-safe)
6. [Custom Conditions & Expression Parsing](#custom-conditions--expression-parsing)
7. [Custom Actions](#custom-actions)
8. [Icons, Animations & Template Rendering](#icons-animations--template-rendering)
9. [Kotlin DSL Reference](#kotlin-dsl-reference)
10. [Custom Modules & Surfaces (`ServiceLoader`)](#custom-modules--surfaces-serviceloader)
11. [Reloading & Error Handling](#reloading--error-handling)
12. [Folia & Thread-Safety Contract](#folia--thread-safety-contract)

---

## Installation & Setup

Add `placard-api` as `compileOnly` (Placard provides the runtime at startup):

### Gradle (Kotlin DSL)
```kotlin
repositories {
    maven("https://jitpack.io") // or your configured Maven repo
}

dependencies {
    compileOnly("com.github.fraiocc.placard:placard-api:0.9.6")
    // Or if published to Maven / GitHub Packages:
    // compileOnly("cc.fraio:placard-api:0.9.6")
}
```

### Gradle (Groovy)
```groovy
repositories {
    maven { url 'https://jitpack.io' }
}

dependencies {
    compileOnly 'com.github.fraiocc.placard:placard-api:0.9.6'
}
```

### `paper-plugin.yml`
Declare Placard as a dependency so it loads before your plugin:
```yaml
dependencies:
  server:
    Placard:
      load: BEFORE
      required: true # set false for soft-depend
```

---

## Accessing the `Placard` Service

You can access `Placard` either via `PlacardProvider` or Bukkit's `ServicesManager`:

### Kotlin
```kotlin
import cc.fraio.placard.api.Placard
import cc.fraio.placard.api.PlacardProvider

val placard: Placard = PlacardProvider.get()
// Or nullable for soft dependencies:
val optionalPlacard: Placard? = PlacardProvider.getOrNull()
```

### Java
```java
import cc.fraio.placard.api.Placard;
import cc.fraio.placard.api.PlacardProvider;
import org.bukkit.Bukkit;

Placard placard = PlacardProvider.get();

// Equivalent Bukkit ServicesManager lookup:
Placard viaServices = Bukkit.getServicesManager().load(Placard.class);
```

---

## Controlling Viewers at Runtime

Look up any online player's `ViewerSession` via `placard.viewers.get(uuid)` and control their active profile or surfaces dynamically (e.g., during PvP duels, cutscenes, or minigames):

```kotlin
val session = placard.viewers.get(player.uniqueId) ?: return

// Inspect client capabilities (ViaVersion / protocol-aware)
val supportsHeads = session.capabilities.supportsObjectComponents
val supportsDisplay = session.capabilities.supportsDisplayEntities

// Force a specific profile during a match (session-only by default: persist = false)
// If the player disconnects mid-match, their saved database profile is untouched.
placard.setProfileOverride(player.uniqueId, "arena_pvp")
placard.setProfileOverride(player.uniqueId, null) // restore automatic condition selection

// Pass persist = true to also save the override to SQLite
placard.setProfileOverride(player.uniqueId, "vip", persist = true)

// Toggle a surface per-player at runtime (persist = false by default)
placard.setSurfaceEnabled(player.uniqueId, "sidebar", false)
placard.setSurfaceEnabled(player.uniqueId, "sidebar", true)

// Force immediate profile re-evaluation and surface re-render
placard.refreshViewer(player.uniqueId)
```

Built-in surface IDs: `"nametag"`, `"belowname"`, `"hologram"`, `"sidebar"`, `"tablist"`, `"bossbar"`.

---

## Programmatic Holograms

Holograms registered with `HologramSource.API` are kept in memory, never overwritten by `/placard reload`, and support full MiniMessage templates, sprites/heads, conditions, and click actions.

### Kotlin DSL
```kotlin
import cc.fraio.placard.api.dsl.placard

placard(placard) {
    hologram("arena_top_kills") {
        location("world", 0.5, 66.0, 0.5)
        viewDistance = 96.0
        conditionExpression("world:world and permission:arena.play")
        lines(
            "<gold><bold>TOP KILLERS</bold></gold>",
            "<gray>#1 <white><ph:arena_top_1></white>",
            "<gray>Click to join queue!",
        )
        style {
            billboard = "CENTER"
            alignment = "CENTER"
            scale(1.2f)
            shadow = true
            backgroundColor = 0x80000000.toInt()
        }
        clickAction("[arena_join] ranked")
    }
}
```

### Updating & Removing Holograms
```kotlin
// Re-registering the same ID updates lines/location/style seamlessly
val existing = placard.holograms.get("arena_top_kills")
if (existing != null) {
    placard.holograms.register(existing.copy(lines = listOf("<green>Queue Open!")))
}

// Remove when done
placard.holograms.unregister("arena_top_kills")
```

### Java
```java
import cc.fraio.placard.api.hologram.*;
import java.util.List;

HologramDefinition holo = new HologramDefinition(
    "spawn_welcome",
    HologramSource.API,
    new HologramLocation("world", 0.5, 66.0, 0.5, 0f, 0f),
    List.of("<aqua><bold>Welcome!</bold></aqua>", "<gray>Hello <ph:player_name>"),
    64.0,
    placard.getConditions().parse("world:world"),
    null,
    new HologramStyle(),
    List.of("[message] <green>Welcome to the server!")
);
placard.getHolograms().register(holo);
```

---

## Custom Placeholders (Folia-Safe)

Register custom placeholders usable anywhere as `<ph:my_id>`, `<ph:my_id:arg>`, or `%my_id%`.

- **`ThreadAffinity.ANY`**: Safe to call from any thread (async batch builders, other Folia regions). Use this for `ConcurrentHashMap`-backed stats, kills, coins, ELO, etc.
- **`ThreadAffinity.ENTITY`**: Sampled automatically on the player's owning Folia entity thread each tick and cached for cross-region / async reads. Use this when reading Bukkit entity state (`player.health`, `player.inventory`, etc.).
- **`perViewer = false`**: Marks global placeholders (like server player count or TPS) so `TemplateEngine` can memoize one rendered `Component` across all viewers.
- **Security**: Outputs are treated as plain text (MiniMessage-escaped) by default. Set `trustedMiniMessage = true` on `PlaceholderValue` only when returning trusted MiniMessage markup.

```kotlin
import cc.fraio.placard.api.placeholder.*
import cc.fraio.placard.api.viewer.ViewerSession

placard.placeholders.register(object : PlaceholderProvider {
    override val id: String = "elo"
    override val affinity: ThreadAffinity = ThreadAffinity.ANY
    override val perViewer: Boolean = true

    override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue {
        val rating = eloMap[viewer.uuid] ?: 1000
        return PlaceholderValue(rating.toString())
    }
})

// Clean up in your plugin's onDisable():
placard.placeholders.unregister("elo")
```

**PlaceholderAPI** and **MiniPlaceholders (3.x)** are hooked automatically when installed.

---

## Custom Conditions & Expression Parsing

Register reusable condition factories that work in `profiles/*.yml`, holograms, sidebar boards, bossbars, belowname, and `<cond:...>` template tags:

```kotlin
import cc.fraio.placard.api.condition.Condition

placard.conditions.register("in_combat") { _ ->
    Condition { viewer -> combatManager.isInCombat(viewer.uuid) }
}

placard.conditions.register("min_elo") { args ->
    val required = args.trim().toIntOrNull() ?: 0
    Condition { viewer -> (eloMap[viewer.uuid] ?: 0) >= required }
}
```

Use them in YAML or parse full boolean expressions from code:
```kotlin
val cond = placard.conditions.parse("in_combat and min_elo:1500 and not world:lobby")
if (cond.evaluate(session)) {
    // viewer matches
}
```

---

## Custom Actions

Actions are triggered by clickable holograms (`click-actions: ["[arena_join] ranked"]`) or custom surfaces:

```kotlin
import cc.fraio.placard.api.action.Action
import cc.fraio.placard.api.action.ActionContext
import cc.fraio.placard.api.viewer.ViewerSession

placard.actions.register(object : Action {
    override val id: String = "arena_join"

    override fun execute(viewer: ViewerSession, context: ActionContext) {
        // Executed on the viewer's owning Folia entity thread
        val queueName = context.arguments
        queueManager.join(viewer.uuid, queueName)
    }
})
```

Built-in actions: `[message] <minimessage>`, `[command] <console cmd>`, `[player_command] <player cmd>`, and the `"hologram_click"` hook action.

---

## Icons, Animations & Template Rendering

Register custom icons (`<icon:alias>`) and frame animations (`<anim:id>`), and compile/render Placard templates directly into Adventure `Component`s:

```kotlin
import cc.fraio.placard.api.text.*

// Register a custom 1.21.9+ sprite icon and a head icon
placard.icons.register(
    IconDefinition.Sprite(
        alias = "sword",
        atlas = "minecraft:items",
        sprite = "minecraft:item/diamond_sword",
        fallback = "<aqua>[S]</aqua>",
    )
)
placard.icons.register(
    IconDefinition.Head(
        alias = "target_head",
        source = "<ph:player_name>",
        hat = true,
        fallback = "<gray>[?]</gray>",
    )
)

// Compile once (cached & memoized), render per viewer
val template: Template = placard.templates.compile("<icon:sword> <gold><ph:player_name></gold> <gray>(<ph:elo>)</gray>")
val component = template.render(RenderContext(session, placard.currentTick()))
player.sendMessage(component)
```

---

## Kotlin DSL Reference

`cc.fraio.placard.api.dsl.placard(instance) { ... }` provides concise builders for every registry:

```kotlin
import cc.fraio.placard.api.dsl.placard
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity

placard(placard) {
    spriteIcon("rank_gold", "minecraft:items", "minecraft:item/gold_ingot", "<gold>[G]</gold>")
    headIcon("self", "<ph:player_name>", hat = true)
    animation("pulse", intervalTicks = 10, "<gold>★</gold>", "<yellow>☆</yellow>")

    placeholder("elo", ThreadAffinity.ANY) { viewer, _ ->
        PlaceholderValue((eloMap[viewer.uuid] ?: 1000).toString())
    }

    condition("in_combat") {
        cc.fraio.placard.api.condition.Condition { viewer -> combatManager.isInCombat(viewer.uuid) }
    }

    action("arena_join") { viewer, ctx ->
        queueManager.join(viewer.uuid, ctx.arguments)
    }

    profile("combat") {
        priority = 50
        condition = parseCondition("in_combat")
        // surface(myCustomSurfaceConfig)
    }
}
```

---

## Custom Modules & Surfaces (`ServiceLoader`)

Extend Placard with your own packet display surface by implementing `PlacardModule` and `Surface`:

1. Implement `cc.fraio.placard.api.module.PlacardModule`:
```kotlin
class ActionBarModule : PlacardModule {
    override val id: String = "actionbar"

    override fun enable(context: ModuleContext) {
        context.registerSurface(ActionBarSurface(context.placard))
    }

    override fun disable() {}
    override fun reload() {}
}
```
2. Register the implementation in `src/main/resources/META-INF/services/cc.fraio.placard.api.module.PlacardModule`:
```text
com.example.myplugin.ActionBarModule
```
3. Implement `Surface`:
   - `tick(viewer)` is always invoked on `viewer`'s owning Folia entity thread.
   - `onViewerRespawn(viewer)` is invoked after `PlayerRespawnEvent` so client-side entities wiped by `RESPAWN` can be re-spawned.
   - Server owners can disable any module (built-in or third-party) via `disabled-modules` in `config.yml`.

---

## Reloading & Error Handling

```kotlin
when (val result = placard.reload()) {
    is ReloadResult.Success -> logger.info("Placard reloaded in ${result.durationMillis}ms")
    is ReloadResult.Failure -> {
        for (err in result.errors) {
            logger.warning("${err.file} [${err.path}]: ${err.reason}")
        }
    }
}
```
If validation fails, Placard preserves the previously active configuration atomically.

---

## Folia & Thread-Safety Contract

| API Surface | Thread Safety | Calling / Callback Thread |
|---|---|---|
| `PlacardProvider.get()` | Thread-safe | Any thread after `onEnable` |
| `profiles`, `holograms`, `icons`, `animations`, `placeholders`, `conditions`, `actions` | Thread-safe (`ConcurrentHashMap` / atomic snapshots) | Any thread |
| `setProfileOverride`, `setSurfaceEnabled`, `refreshViewer` | Thread-safe | Any thread (dispatches entity work to viewer's Folia scheduler) |
| `PlaceholderProvider.resolve` (`ANY`) | Must be thread-safe | Async batch threads & any Folia region thread |
| `PlaceholderProvider.resolve` (`ENTITY`) | Entity-thread confined | Viewer's owning Folia entity thread |
| `Action.execute` | Entity-thread confined | Viewer's owning Folia entity thread |
| `Surface.tick` / `onViewerRespawn` | Entity-thread confined | Viewer's owning Folia entity thread |
| `PlacardModule.enable` / `disable` / `reload` | Synchronized lifecycle | Main / global lifecycle thread |
