<div align="center">

<a href="https://fraio.cc"><img src="https://cdn.fraio.cc/fraio.svg" alt="Fraio" width="96"></a>

# Placard

**Modular, per-viewer packet display engine for your Minecraft server.**

Supports Paper, Purpur and **Folia** (`1.21.11` & `26.x`).

<p align="center">
  <a href="https://modrinth.com/plugin/placard"><img src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/available/modrinth_vector.svg" alt="Available on Modrinth" height="48"></a>&nbsp;&nbsp;&nbsp;
  <a href="https://hangar.papermc.io/fraio/placard"><img src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/available/hangar_vector.svg" alt="Available on Hangar" height="48"></a>&nbsp;&nbsp;&nbsp;
  <a href="https://discord.gg/N9Jr94Wvcf"><img src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/social/discord-plural_vector.svg" alt="Join our Discord" height="48"></a>
</p>

<p align="center">
  <a href="https://github.com/fraiocc/placard/releases/latest"><img src="https://comet.fraio.cc/api/badge/fraiocc/placard?style=strip" alt="Releases"></a>
</p>

Found a bug? Report it at [report.fraio.cc](https://report.fraio.cc)

</div>

---

## Features

- **Six packet-based surfaces.**
  - **Nametags** (`DISPLAY` & `TEAM`): Multi-line virtual `text_display` passengers with merged passenger lists, `name_tag_distance` support on `26.2+`, collision rules, sneak hiding, and per-target placeholder rendering.
  - **Belowname**: Packet-based `BELOW_NAME` scoreboard slot (`slot 2`) with per-target numeric scores, MiniMessage titles, `1.20.3+` `fancy-display` (`ScoreNumberFormat`), `O(N)` shared batch diffing, and automatic conflict resync.
  - **Holograms**: 64-block spatial-grid indexed, distance-hysteresis `text_display` holograms with full styling (`billboard`, `alignment`, `scale`, `translation`, `background-color`, `text-opacity`, `line-width`, `shadow`, `see-through`) and virtual `Interaction` click targets.
  - **Sidebar**: Flicker-free component lines (up to 15), multi-board condition selection, `ScoreNumberFormat` (`blank`, `default`, `fixed:<template>`), and automatic resync against external scoreboard conflicts.
  - **Tablist**: Diffed header/footer, per-viewer display names, `UPDATE_LIST_ORDER` sorting (`NONE`, `ALPHABETICAL`, `PROFILE_PRIORITY`, `PLACEHOLDER`), single-packet batching, async `O(N)` rebuilds with `O(1)` shared deltas, **playerlist objective** (slot `0`, `INTEGER`/`HEARTS`, `fancy-value`), **custom multi-layout grids** (`COLUMNS`/`ROWS`, fixed slots, skins, player groups with overflow), and lock-free `ADD_PLAYER` re-apply hooks.
  - **Bossbar**: Multi-bar per-profile boss bars with condition filtering, dynamic templated `text`, `progress`, `color`, and `overlay`, flags, and minimal per-field packet diffing.
- **MiniMessage + Object Components (`1.21.9+`).** Built-in `<icon:alias>` for atlas `<sprite>` and player `<head>` components with automatic `<fallback>` for older clients, `<anim:id>` frame animations, `<cond:expr>...</cond>` inline conditionals, `%placeholder%` shorthand, and optional legacy `&`/`&#RRGGBB` conversion.
- **Server List MOTD & Velocity companion.** Native `1.21.9+` / `26.x` atlas sprite MOTDs with pixel-accurate `<center>`, 16-color hover lists, custom version text, rotating 64×64 PNG favicons (`motd-icons/`), Minecraft `26.4+` `contact` details, maintenance mode (`/placard maintenance`), plus an optional lightweight `placard-velocity` companion (`3.4+` & `4.x`) with `placard:bridge` live network placeholders.
- **Modular configuration & automatic migration.** Clean folder-based profiles (`profiles/<name>/profile.yml` + `scoreboard.yml`, `tablist.yml`, `nametag.yml`, `bossbar.yml`, `belowname.yml`), `translations/`, `database/`, and 100+ version-annotated default icons in `icons.yml`. Legacy setups can opt in via `use-new-config-system: true` to back up everything to `.old/` and migrate losslessly.
- **Per-viewer profiles & conditions.** Prioritized YAML profiles with per-surface `enabled` toggles and rich boolean expressions (`permission:`, `group:`, `in_group:`, `weight:`, `meta:`, `server:`, `world:` wildcards, `player:`, `protocol:`, `client:`, `gamemode:`, `sneaking`, `invisible`, `region:`, `distance:`, `y:`, and `%placeholder%` operators `==`, `!=`, `>`, `<`, `>=`, `<=`, `between`, `in`, `contains`, `startsWith`, `endsWith`, `matches` with `and`/`or`/`not`) plus persistent per-player profile overrides and surface toggles in `database/placard.db`.
- **Built-in plugin converters.** Migrate existing configs from **TAB**, **FeatherBoard**, **DecentHolograms**, and **FancyHolograms** using `/placard import <source>`, with clear warnings for unsupported features.
- **Live in-game hologram editor.** Create, edit lines, adjust every `text_display` style property, move, teleport, and remove holograms with full Brigadier tab completion (`/placard hologram edit <id> ...`).
- **Atomic hot reload & hash-tracked auto-updater.** `/placard reload` validates every YAML file before applying changes—invalid configs never disrupt active displays. Config and language files auto-update defaults while preserving user edits and merging missing keys.
- **Native Folia & high-concurrency design.** Per-player entity-scheduler ticking, async SQLite/YAML/skin I/O, value-deduplicated concurrent template caching, compact bitmask session state, and component tree diffing built for 5,000+ viewers.
- **Zero NMS / Reflection.** All packets go through a clean `PacketBackend` SPI backed by external PacketEvents `2.15.1+`. A single Java 21 bytecode jar runs on both `1.21.11` (Java 21) and `26.x` (Java 25+, verified through `26.4`).
- **Lightweight jar.** `PlacardPluginLoader` downloads runtime libraries (`kotlin-stdlib`, `configurate-yaml`, `sqlite-jdbc`) automatically via Paper's library loader.

## Performance

Measured on **500 viewers** (8 Folia region threads) and an extreme **5,000-viewer** stress test (16 region threads) with all 6 surfaces ticking at `interval = 1` (20 Hz):

<p align="center">
  <img src="docs/images/benchmark.svg" alt="Placard Folia Benchmark" width="880">
</p>

## Installation

1. Install [PacketEvents](https://modrinth.com/plugin/packetevents) `2.15.1+` (**required** for Minecraft `26.4+`; `2.14.0+` works on `1.21.11`–`26.3`). [PlaceholderAPI](https://www.spigotmc.org/resources/placeholderapi.6245/) and [MiniPlaceholders](https://modrinth.com/plugin/miniplaceholders) (`3.x`) are optional.
2. Drop `placard-1.6.1.jar` into your `plugins/` folder and start the server (Java 21+ required; Java 25+ for Minecraft `26.x`).
3. Edit the generated files in `plugins/Placard/` (`config.yml`, `icons.yml`, `animations.yml`, `motd.yml`, `profiles/default/`, `translations/`, `holograms/`).
4. Run `/placard reload` in-game to validate and apply changes live.

## Commands

Root command: `/placard` (alias: `/plcd`, base permission: `placard.command`).

| Command | Description | Permission |
| :--- | :--- | :--- |
| `/placard reload` | Validate and reload all configuration files | `placard.command.reload` |
| `/placard profile <id\|reset>` | Override or reset your active profile | `placard.command.profile` |
| `/placard profile create <name>` | Create a new profile folder (or legacy file) with defaults | `placard.command.profile.manage` |
| `/placard profile delete <name>` | Delete a profile folder/file and reload | `placard.command.profile.manage` |
| `/placard toggle <surface>` | Toggle a surface (`nametag`, `belowname`, `hologram`, `sidebar`, `tablist`, `bossbar`) | `placard.command.toggle` |
| `/placard preview <template>` | Preview a MiniMessage / icon template in chat | `placard.command.preview` |
| `/placard icon list` | List all configured sprite and head icons | `placard.command.icon` |
| `/placard icon preview <alias>` | Preview a configured icon in chat | `placard.command.icon` |
| `/placard import <source>` | Import configs from `tab`, `featherboard`, `decentholograms`, or `fancyholograms` | `placard.command.import` |
| `/placard hologram list` | List all loaded holograms | `placard.command.hologram` |
| `/placard hologram create <id> <text>` | Create a hologram at your location | `placard.command.hologram` |
| `/placard hologram edit <id> <action>` | Edit lines, style, view distance, or position | `placard.command.hologram` |
| `/placard hologram remove <id>` | Remove a hologram | `placard.command.hologram` |
| `/placard maintenance [on\|off]` | Toggle Server List MOTD maintenance mode | `placard.command.maintenance` |
| `/placard dump` | Print version, server info, modules, and counts | `placard.command.dump` |
| `/placard debug` | Toggle runtime debug mode | `placard.command.debug` |

## Template Tags & Placeholders

### Tags

| Tag | Description |
| :--- | :--- |
| `<ph:key>` / `%key%` | Inserts a placeholder value (MiniMessage-escaped by default) |
| `<ph_raw:key>` | Inserts a placeholder value parsed as MiniMessage / legacy formatting |
| `<icon:alias>` | Renders a sprite or player head from `icons.yml` (falls back on pre-1.21.9 clients) |
| `<anim:id>` | Renders the current frame of an animation from `animations.yml` |
| `<cond:expr>...</cond>` | Renders inner content only when `expr` evaluates to `true` for the viewer |
| `<fallback>...</fallback>` | Renders inner content only for clients without `1.21.9+` object component support |

### Built-in Placeholders

If **PlaceholderAPI** is installed, any unrecognized placeholder is automatically resolved through PlaceholderAPI.

| Placeholder | Description |
| :--- | :--- |
| `player_name` / `player` | Player's username |
| `player_uuid` | Player's UUID |
| `online` | Current online player count |
| `ping` | Player's latency in milliseconds |
| `world` | Current world name |
| `health` / `max_health` | Current / maximum health (rounded) |
| `level` | Experience level |
| `x`, `y`, `z` | Player's block coordinates |
| `group`, `primary_group`, `prefix`, `suffix`, `group_weight`, `meta:<key>` | LuckPerms rank metadata (when LuckPerms is installed) |
| `network_online`, `network_max`, `server`, `server_online:<name>` | Velocity proxy network counters (when `placard-velocity` is connected) |

## Developer API

Add `placard-api` via [JitPack](https://jitpack.io/#fraiocc/placard) as `compileOnly` in your Gradle build:

```kotlin
repositories {
    maven("https://jitpack.io")
}

dependencies {
    compileOnly("com.github.fraiocc.placard:placard-api:v1.6.1")
}
```

### Kotlin DSL

```kotlin
import cc.fraio.placard.api.PlacardProvider
import cc.fraio.placard.api.dsl.placard
import cc.fraio.placard.api.placeholder.PlaceholderValue

val placard = PlacardProvider.get()

placard(placard) {
    placeholder("elo") { viewer, _ -> PlaceholderValue(getElo(viewer.uuid).toString()) }

    hologram("arena_lobby") {
        location("world", 0.5, 66.0, 0.5)
        lines("<gold><bold>ARENA</bold></gold>", "<gray>Your ELO: <white><ph:elo></white>")
        clickAction("[command] join arena")
    }

    profile("vip") {
        priority = 10
        condition = permission("group.vip") and world("lobby")
    }
}
```

### Custom Surface Modules (`ServiceLoader`)

Implement `cc.fraio.placard.api.module.PlacardModule` and register it in:

```text
META-INF/services/cc.fraio.placard.api.module.PlacardModule
```

You can also register custom `PlaceholderProvider`s (with Folia `ThreadAffinity`), `Condition` factories, and `Action` factories directly on `Placard`. See the [API Guide](docs/api-guide.md) for details.

## Building

```bash
./gradlew clean test build
```

Output jar: `placard-paper/build/libs/placard-1.6.1.jar` (and `placard-velocity/build/libs/placard-velocity-1.6.1.jar` for Velocity).

## Documentation

- [Architecture](docs/architecture.md)
- [Configuration Reference](docs/configuration.md)
- [API Guide](docs/api-guide.md)
- [Sprite & Head Cheatsheet](docs/sprite-head-cheatsheet.md)

## Contributing

Issues and pull requests are welcome. Please read [CONTRIBUTING.md](CONTRIBUTING.md) and our [Code of Conduct](CODE_OF_CONDUCT.md) before submitting changes.

## License

Licensed under the [GNU Lesser General Public License v3.0](LICENSE).

---

<div align="center">
  <sub>Made by Fraio</sub>
</div>
