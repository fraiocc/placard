# API Guide

Add `placard-api` as `compileOnly` in your plugin:

```kotlin
dependencies {
    compileOnly("cc.fraio:placard-api:0.1.0")
}
```

## Accessing the `Placard` Service
Placard registers itself with Bukkit's `ServicesManager` on startup:

```kotlin
val placard = Bukkit.getServicesManager().load(Placard::class.java)
    ?: error("Placard is not loaded")
```

## Kotlin DSL
```kotlin
import cc.fraio.placard.api.dsl.placard

placard(placard) {
    profile("vip") {
        priority = 10
        condition = permission("group.vip")
    }
}
```
You can also register custom `SurfaceConfig` instances inside `profile(...)` via `surface(config)`.

## Custom Modules via `ServiceLoader`
Implement `cc.fraio.placard.api.module.PlacardModule` and register your class in:
`META-INF/services/cc.fraio.placard.api.module.PlacardModule`.

Third-party modules can be disabled by server owners through `disabled-modules` in `config.yml`.

## Custom Placeholders
Register a `PlaceholderProvider` on `placard.placeholders` with its `ThreadAffinity` (`ANY`, `ENTITY`, `REGION`, `ASYNC`):
- Outputs are MiniMessage-escaped by default unless `<ph_raw:id>` is used or `PlaceholderValue.trustedMiniMessage` is `true`.
- **PlaceholderAPI** and **MiniPlaceholders** (3.x) are hooked automatically when installed.

## Custom Conditions & Actions
- Conditions: `placard.conditions.register("my_cond") { args -> Condition { viewer -> ... } }`
- Actions:
```kotlin
placard.actions.register(object : Action {
    override val id: String = "my_action"
    override fun execute(viewer: ViewerSession, context: ActionContext) {
        // handle click or trigger
    }
})
```
