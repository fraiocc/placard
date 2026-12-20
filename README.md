<div align="center">

<a href="https://fraio.cc"><img src="https://cdn.fraio.cc/fraio.svg" alt="Fraio" width="92"></a>

# Placard

Packet-based display engine for **Paper**, **Purpur**, **Folia** (`1.21.11` – `26.4`), and **Velocity** (`3.4+` / `4.x`).

<p align="center">
  <a href="https://modrinth.com/plugin/placard"><img src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/available/modrinth_vector.svg" alt="Available on Modrinth" height="44"></a>&nbsp;&nbsp;&nbsp;
  <a href="https://hangar.papermc.io/fraio/placard"><img src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/available/hangar_vector.svg" alt="Available on Hangar" height="44"></a>&nbsp;&nbsp;&nbsp;
  <a href="https://discord.gg/N9Jr94Wvcf"><img src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/social/discord-plural_vector.svg" alt="Join our Discord" height="44"></a>
</p>

<p align="center">
  <a href="https://github.com/fraiocc/placard/releases/latest"><img src="https://comet.fraio.cc/api/badge/fraiocc/placard?style=strip" alt="Releases"></a>
</p>

</div>

---

Placard draws nametags, belowname, holograms, sidebars, tablists, bossbars, and server list MOTDs purely through packets — no world entities, no NMS, and no main-thread I/O. Every player gets their own view based on prioritized profiles and boolean conditions.

## Surfaces

| Surface | What it does |
| :--- | :--- |
| **Sidebar** | Flicker-free 15-line scoreboards, multi-board conditions, `ScoreNumberFormat` (`blank`, `default`, `fixed`), and external conflict resync. |
| **Tablist** | Diffed header/footer, optional `player-format`, `UPDATE_LIST_ORDER` sorting, playerlist objective (`INTEGER`/`HEARTS`), and custom 80-slot grid layouts. |
| **Nametags** | Multi-line `text_display` passengers (with `26.2+` `name_tag_distance` and passenger merging) or classic `TEAM` prefix/suffix with collision and sneak rules. |
| **Belowname** | Packet `BELOW_NAME` slot with per-target scores, `1.20.3+` `fancy-display`, `O(N)` batch diffing, and conflict resync. |
| **Holograms** | Spatial-grid `text_display` holograms with inline spinning 3D `[item:...]` / `[block:...]` displays, per-viewer pages, hover scale/lines, ranged clicks, live editor, and floating popups. |
| **Bossbars** | Multiple simultaneous bars per profile with condition filtering, dynamic `progress`/`color`/`overlay`/flags, and per-field diffing. |
| **Server List MOTD** | Rotating MOTDs with `1.21.9+` atlas sprites, pixel-centered `<center>`, hover lists, custom version text, `26.4+` `contact`, 64×64 favicons, and maintenance mode. |

## Core Design

- **Zero NMS, Folia-native.** Backed by external PacketEvents (`2.15.1+` on `26.4+`, `2.14.0+` on `1.21.11`–`26.3`). Single Java 21 bytecode JAR runs on both `1.21.11` (Java 21) and `26.x` (Java 25+).
- **Modular profiles & safe reloads.** Profiles live in `profiles/<name>/` (`profile.yml` + per-surface YAMLs), with `translations/` and `database/`. `/placard reload` validates every file atomically before applying; legacy setups can migrate automatically with a full `.old/` backup.
- **Conditions & LuckPerms.** Combine `permission:`, `group:`, `in_group:`, `weight:`, `meta:`, `world:` wildcards, `server:`, `region:`, `protocol:`, `client:`, and `%placeholder%` operators with `and` / `or` / `not`.
- **Icons & built-in animations.** 100+ version-annotated (`1.21.9+`–`26.4+`) sprites and player heads via `<icon:alias>` with `<fallback>`, plus zero-config `<scroll>` and `<anim_gradient>` tags alongside `animations.yml`.
- **Drop-in converters.** Import existing configs from **TAB**, **FeatherBoard**, **DecentHolograms**, and **FancyHolograms** via `/placard import <source>`.

## Performance

Measured at 20 Hz (`interval = 1`) with all 6 in-game surfaces and hover holograms active:

<p align="center">
  <img src="docs/images/benchmark.svg" alt="Placard Folia Benchmark" width="880">
</p>

- **500 live bots (Folia `26.3`, equal `200 ms` refresh vs TAB):** `-16.3%` packets/sec (`96.3k` vs `115.1k`), `-43.4 s` join CPU, `-31.5 MB` RAM, steady CPU `2.42` vs `2.40` cores.
- **500 viewers (8 Folia region threads, 20 Hz):** `1.29 ms` wall tick (`2.6%` budget), `5.37 ms` total CPU (including hover raycasting).
- **5,000 viewers (16 region threads, 20 Hz):** `5.26 ms` wall tick (`10.5%` budget), `32.4 MB` heap (`6.6 KB/player`), `0` errors.

## Quick Start

1. Install [PacketEvents](https://modrinth.com/plugin/packetevents) `2.15.1+` (`2.14.0+` on `1.21.11`–`26.3`). LuckPerms, PlaceholderAPI, and MiniPlaceholders `3.x` are optional.
2. Drop `placard-1.7.1.jar` into `plugins/` and start the server.
3. Edit `plugins/Placard/profiles/default/` (or create a profile with `/placard profile create <name>`).
4. Run `/placard reload`.

```yaml
# plugins/Placard/profiles/default/scoreboard.yml
title: "<anim_gradient:#ffd23f:#3ee0d0><bold>PLACARD</bold></anim_gradient>"
number-format: blank
lines:
  - "<gray>Player: <white><ph:player_name>"
  - "<gray>Health: <red><ph:health><dark_gray>/<gray><ph:max_health>"
  - "<gray>Online: <green><ph:network_online>"
```

## Velocity Companion (Optional)

Drop `placard-velocity-1.7.1.jar` (`53 KB`, no extra dependencies) into Velocity `3.4+` / `4.x` `plugins/` to add proxy-level MOTD (`/vplacard`) and the spoof-safe `placard:bridge` channel. Backend servers automatically gain `<ph:network_online>`, `<ph:network_max>`, `<ph:server>`, `<ph:server_online:<name>>`, and the `server:` condition without central config lock-in.

## Developer API

```kotlin
repositories {
    maven("https://jitpack.io")
}

dependencies {
    compileOnly("com.github.fraiocc.placard:placard-api:v1.7.1")
}
```

```kotlin
val placard = PlacardProvider.get()

placard(placard) {
    placeholder("elo") { viewer, _ -> PlaceholderValue(getElo(viewer.uuid).toString()) }

    hologram("arena_board") {
        location("world", 0.5, 66.0, 0.5)
        page("[item:diamond_sword scale=0.8 spin=true]", "<gold>Page <ph:holo_page>/<ph:holo_pages>: Kills")
        page("[block:emerald_block scale=0.6 spin=true]", "<green>Page <ph:holo_page>/<ph:holo_pages>: Wins")
        clickAction("[next_page]")
    }
}

placard.spawnPopup(PopupSpec(HologramLocation("world", 0.5, 67.5, 0.5), "<gold>+250 XP"))
```

Custom surfaces can also be registered via `ServiceLoader` (`META-INF/services/cc.fraio.placard.api.module.PlacardModule`).

## Documentation & Building

- [Configuration Reference](docs/configuration.md) · [Developer API Guide](docs/api-guide.md) · [Architecture](docs/architecture.md) · [Sprite & Head Cheatsheet](docs/sprite-head-cheatsheet.md)
- Bug reports: [report.fraio.cc](https://report.fraio.cc)

```bash
./gradlew clean test build
```

Output jars: `placard-paper/build/libs/placard-1.7.1.jar` and `placard-velocity/build/libs/placard-velocity-1.7.1.jar`.

## Contributing & License

Issues and pull requests are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md) and [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md).  
Licensed under [LGPL-3.0](LICENSE).
