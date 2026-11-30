# API Guide

Add `placard-api` as `compileOnly` in your plugin:

```kotlin
dependencies {
    compileOnly("cc.fraio:placard-api:0.1.0")
}
```

## Kotlin DSL
```kotlin
import cc.fraio.placard.api.dsl.placard

placard(placardInstance) {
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

## Custom Conditions & Actions
- Conditions: `placard.conditions.register("my_cond") { args -> Condition { viewer -> ... } }`
- Actions: `placard.actions.register("my_action") { args -> Action { viewer -> ... } }`
