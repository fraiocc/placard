# Architecture

Placard is organized as a multi-module Gradle build with strict separation between public API, core engine, packet transport, and surface modules:

- `placard-api`: Public interfaces (`Placard`, `Surface`, `ViewerSession`, `ViewerCapabilities`, `Profile`, `Template`, `PlaceholderProvider`, `Condition`, `Action`, `Animation`, `HologramDefinition`, `HologramStyle`, `PlacardModule`) and Kotlin DSL (`cc.fraio.placard.api.dsl`). Zero PacketEvents types.
- `placard-core`: Viewer lifecycle, MiniMessage template engine (`<ph>`, `<ph_raw>`, `%...%`, `<icon>`, `<anim>`, `<cond>`, `<fallback>`, legacy `&`/`&#RRGGBB`), icon/skin/animation/placeholder/condition/profile registries, Configurate YAML loader (with schema migration), SQLite & YAML storage, plugin converters (`TAB`, `FeatherBoard`, `DecentHolograms`, `FancyHolograms`), and the split `PacketBackend` SPI (`EntityPackets`, `ScoreboardPackets`, `TabPackets`, `AttributePackets`, `BossBarPackets`).
- `placard-packets-packetevents`: External `compileOnly` PacketEvents 2.x implementation of `PacketBackend`, split into focused packet classes (`PacketEventsEntityPackets`, `PacketEventsScoreboardPackets`, `PacketEventsTabPackets`, `PacketEventsAttributePackets`, `PacketEventsBossBarPackets`).
- `placard-surface-nametag`: `DISPLAY` (virtual `text_display` passenger + merged passenger list + `name_tag_distance` on `26.2+`) and `TEAM` nametag modes, with per-target placeholder evaluation and Netty-safe dispatch.
- `placard-surface-hologram`: Distance-hysteresis `text_display` holograms, full `HologramStyle` support, live style/location respawn, and virtual `Interaction` click targets.
- `placard-surface-sidebar`: Diffed component-based sidebar objectives (`ScoreNumberFormat`: `blank`, `default`, `fixed`), multi-board condition selection, and external scoreboard conflict resync.
- `placard-surface-tablist`: Diffed header/footer, per-viewer display names, `UPDATE_LIST_ORDER` sorting (`NONE`, `ALPHABETICAL`, `PROFILE_PRIORITY`, `PLACEHOLDER`), single-packet `sendPlayerInfoBatch`, `O(N)` per-tick caches, and `ADD_PLAYER` re-apply hook.
- `placard-surface-bossbar`: Multi-bar per-profile boss bars with condition filtering, dynamic templated `text`, `progress`, `color`, and `overlay`, flags, and per-field packet diffing.
- `placard-paper`: Paper/Folia bootstrap (`PlacardPluginLoader` downloads `kotlin-stdlib`, `configurate-yaml`, and `sqlite-jdbc` from Maven Central), `PaperScheduler`, Brigadier commands (`PlacardCommands` & `HologramCommands` via `LifecycleEvents.COMMANDS`), `PlaceholderAPI` & `MiniPlaceholders` hooks, bStats (`35807`), and Shadow jar assembly.

## Single-Jar Compatibility
All modules compile to Java 21 bytecode (`--release 21`) against `paper-api:1.21.11-R0.1-SNAPSHOT`, allowing one jar to run on both `1.21.11` (Java 21) and `26.x` (Java 25+).

## Performance Notes (500+ Viewers)
- Compiled templates are cached in a bounded lock-free concurrent map (`ConcurrentHashMap`).
- Sidebar, tablist, bossbar, hologram, and nametag surfaces diff rendered `Component` trees and only emit packets when content changes.
- Tablist batches player-info updates into a single packet per tick and caches shared name/sort lookups (`O(N)` per tick).
- Nametag & hologram text updates use metadata-only packets instead of respawning entities.
