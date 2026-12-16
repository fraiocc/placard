# Configuration Reference

All files live under `plugins/Placard/` and are validated on `/placard reload`. If validation fails, the active configuration is preserved.

## Directory Layout (New Modular System)
```text
plugins/Placard/
├── config.yml                  # Main plugin settings (schema-version: 4)
├── icons.yml                   # 100+ version-annotated sprite & player head icons
├── animations.yml              # Reusable frame animations
├── motd.yml                    # Server List MOTD & maintenance mode
├── motd-icons/                 # Optional 64x64 PNG server icons
├── database/
│   └── placard.db              # SQLite player preferences (+ -wal / -shm)
├── translations/
│   ├── en.yml
│   └── tr.yml
├── holograms/                  # Per-hologram YAML files
└── profiles/
    └── default/
        ├── profile.yml         # id, priority, condition, and per-surface enabled toggles
        ├── nametag.yml
        ├── scoreboard.yml      # (sidebar.yml alias also accepted)
        ├── tablist.yml
        ├── bossbar.yml
        └── belowname.yml
```

### Migrating from Legacy Configs
Fresh installs start directly in the modular layout (`use-new-config-system: true`). Existing legacy setups keep `use-new-config-system: false` until you opt in:
1. Set `use-new-config-system: true` in `config.yml`.
2. Restart the server (recommended so `placard.db` moves cleanly) or run `/placard reload`.
3. Placard automatically backs up every old file to `plugins/Placard/.old/<timestamp>/` and migrates `config.yml`, `lang/` → `translations/`, `placard.db*` → `database/`, and flat `profiles/*.yml` → `profiles/<id>/profile.yml` + per-surface YAML files losslessly.

## `config.yml`
```yaml
schema-version: 4
use-new-config-system: true

general:
  language: en
  debug: false
  update-checker: true

formatting:
  legacy-ampersand: true
  head-loading-fallback: "<gray>[?]</gray>"
  colors:
    primary: "#8fa8ff"
    secondary: "#9ad1c4"
    error: "#e58b8b"

modules:
  disabled: []

performance:
  update-intervals:
    nametag: 1
    hologram: 2
    sidebar: 1
    tablist: 1
    bossbar: 1
    belowname: 1
```
- `schema-version`: Automatically updated on startup/reload (`ConfigUpdater` replaces unmodified default files in full and merges only missing keys into customized files, including `translations/*.yml`).
- `use-new-config-system`: Enables the modular directory layout and triggers automatic `.old/` backup + migration on legacy setups.
- `formatting.legacy-ampersand`: Converts legacy `&a` / `&#RRGGBB` codes to MiniMessage before parsing.
- `modules.disabled`: Module IDs to skip at startup (`nametag`, `belowname`, `hologram`, `sidebar`, `tablist`, `bossbar`, or third-party module IDs).
- `performance.update-intervals`: Tick intervals (`>= 1`) per surface.
- `formatting.colors`: `#RRGGBB` values behind the `<primary>`, `<secondary>` and `<error>` tags used in `translations/*.yml`.

## `icons.yml`
```yaml
icons:
  coin:
    type: sprite
    atlas: "minecraft:items"
    sprite: "minecraft:item/gold_nugget"
    fallback: "<gold>[C]</gold>"
  self_head:
    type: head
    source: "<ph:player_name>"
    hat: true
    fallback: "<gray>[H]</gray>"
```

## `animations.yml`
```yaml
animations:
  sparkle:
    interval: 10
    frames:
      - "<gold>*</gold>"
      - "<yellow>+</yellow>"
```
Use `<anim:sparkle>` inside any template.

## `profiles/<name>/`
Each profile lives in its own folder under `profiles/<name>/` with a `profile.yml` header and separate per-surface YAML files (`nametag.yml`, `scoreboard.yml`, `tablist.yml`, `bossbar.yml`, `belowname.yml`). Flat `profiles/*.yml` files remain supported for backward compatibility and `/placard import`.

```yaml
# profiles/default/profile.yml
id: default
priority: 0
condition: "true"

surfaces:
  nametag: true
  scoreboard: true
  tablist: true
  bossbar: false
  belowname: false
```

### Conditions
Supported expressions:
- `true`, `false`
- `permission:<node>`, `any_permission:<a,b>`, `all_permissions:<a,b>`
- `group:<name[,name2]>`, `in_group:<name[,name2]>`, `weight:<op><num>`, `meta:<key> <op> <value>` (LuckPerms, with `group.<name>` permission fallback)
- `server:<name[,name2]>` (Velocity backend server name via `placard-velocity` bridge)
- `world:<name>` (supports comma lists and `*` wildcards, e.g. `world:lobby,arena_*`)
- `player:<name[,name2]>`, `uuid:<uuid[,uuid2]>`
- `profile:<id[,id2]>`, `surface:<surface_id>`
- `protocol:<num>`, `protocol:>=|<|<=|>|==|!=<num>`, `protocol:<min..max>`
- `client:<objects|display|number_format|list_order|nametag_distance>`
- `sneaking`, `invisible`, `spectator`, `gamemode:<mode[,mode2]>`
- `y:<op><num>` / `altitude:<min..max>`
- `region:<world>:<x1>,<y1>,<z1>..<x2>,<y2>,<z2>`
- `distance:<world>:<x>,<y>,<z>:<radius>`
- `placeholder:<key>` or `placeholder:<key> <op> <value>` or shorthand `%<key>% <op> <value>`:
  - Numeric/equality: `==`, `!=`, `>`, `<`, `>=`, `<=`, `between <min..max>`
  - String/set: `contains` (`~=`), `startsWith` (`^=`), `endsWith` (`$=`), `matches` / `regex`, `in <a,b,c>`
  - Dynamic right-hand side: `%health% < %max_health%`; quote values containing spaces or keywords (`"Grand Master"`)
- Combine with `and`/`&&`, `or`/`||`, `not`/`!`, and parentheses `(...)`.

### `nametag`
```yaml
nametag:
  mode: DISPLAY # DISPLAY or TEAM
  offset:
    x: 0.0
    y: 0.25
    z: 0.0
  lines:
    - "<icon:self_head> <gradient:aqua:blue><ph:player_name></gradient>"
  prefix: "" # used in TEAM mode
  suffix: "" # used in TEAM mode
  collision: ALWAYS # ALWAYS, NEVER, PUSH_OTHER_TEAMS, PUSH_OWN_TEAM
  hide-when-sneaking: false
```

### `sidebar`
Supports either a single board or multiple prioritized `boards` with conditions (max 15 lines):
```yaml
sidebar:
  title: "<gradient:aqua:blue><bold>PLACARD</bold></gradient>"
  number-format: blank # blank, default, or fixed:<template>
  lines:
    - "<gray>Player: <white><ph:player_name></white>"
    - "<gray>Online: <green><ph:online></green>"
```
Multi-board format:
```yaml
sidebar:
  boards:
    combat:
      priority: 10
      condition: "world:arena"
      title: "<red><bold>ARENA</bold></red>"
      number-format: blank
      lines:
        - "<gray>HP: <red><ph:health>/<ph:max_health></red>"
    default:
      priority: 0
      condition: "true"
      title: "<gradient:aqua:blue><bold>PLACARD</bold></gradient>"
      lines:
        - "<gray>Online: <green><ph:online></green>"
```

### `tablist`
```yaml
tablist:
  sort-mode: ALPHABETICAL # NONE, ALPHABETICAL, PROFILE_PRIORITY, PLACEHOLDER
  sort-placeholder: "" # used when sort-mode is PLACEHOLDER
  header:
    - "<gradient:aqua:blue><bold>PLACARD</bold></gradient>"
  footer:
    - "<gray>Ping: <yellow><ph:ping>ms</yellow>"
  player-format: "<icon:self_head> <white><ph:player_name></white>"
  objective: # optional playerlist objective (scoreboard slot 0)
    enabled: false
    condition: "true"
    value: "<ph:ping>"
    fancy-value: "<gray><ph:ping>ms" # optional 1.20.3+ ScoreNumberFormat.Fixed
    # number-format: default # default, blank, or fixed:<template>
    render-type: INTEGER # INTEGER or HEARTS
  layouts: # optional custom tablist grid (replaces vanilla list when a layout matches)
    default:
      enabled: false
      priority: 0
      condition: "true"
      direction: COLUMNS # COLUMNS or ROWS
      slots: 80 # 1..80
      default-skin: "" # optional: self, player:<name>, texture:<base64>
      empty-slot-ping: 1000
      fixed-slots:
        1: "<gold><bold>SERVER"
        2:
          text: "<gray>Online: <white><ph:online>"
          skin: "self"
          ping: 0
      groups:
        staff:
          condition: "permission:group.staff"
          slots: ["21-40"]
          format: "<red>[Staff] <white><ph:player_name>"
          overflow-text: "<gray>... +<ph:remaining> more"
        players:
          condition: "true"
          slots: ["41-80"]
          overflow-text: "<gray>... +<ph:remaining> more"
```

### `bossbar`
Supports multiple simultaneous bars per profile with dynamic templates for `text`, `progress` (`0.0`–`1.0` or `0`–`100`), `color`, and `overlay`:
```yaml
bossbar:
  bars:
    welcome:
      priority: 10
      condition: "true"
      text: "<gold>Welcome <white><ph:player_name></white>!"
      progress: "1.0"
      color: "YELLOW" # PINK, BLUE, RED, GREEN, YELLOW, PURPLE, WHITE
      overlay: "NOTCHED_10" # PROGRESS, NOTCHED_6, NOTCHED_10, NOTCHED_12, NOTCHED_20
      flags: [] # DARKEN_SCREEN, PLAY_BOSS_MUSIC, CREATE_WORLD_FOG
```

### `belowname`
Displays a per-target score and label below player nametags (`BELOW_NAME` scoreboard slot `2`):
```yaml
belowname:
  enabled: true
  condition: "true"
  number: "<ph:health>"
  text: "<red>HP</red>"
  fancy-display: "<red><ph:health> ❤</red>" # optional 1.20.3+ ScoreNumberFormat.Fixed
  # number-format: default # default, blank, or fixed:<template>
```

## `holograms/*.yml`
```yaml
id: spawn
view-distance: 48.0
location:
  world: world
  x: 0.5
  y: 65.5
  z: 0.5
  yaw: 0.0
  pitch: 0.0
condition: "true" # optional
click-actions: # optional: [message] <text>, [command] <cmd>, [player_command] <cmd>
  - "[message] <green>Welcome, <ph:player_name>!</green>"
lines:
  - "<gradient:aqua:blue><bold>Welcome!</bold></gradient>"
  - "<gray>Online: <white><ph:online></white>"
style:
  billboard: CENTER # CENTER, FIXED, HORIZONTAL, VERTICAL
  alignment: CENTER # CENTER, LEFT, RIGHT
  scale:
    x: 1.0
    y: 1.0
    z: 1.0
  translation:
    x: 0.0
    y: 0.0
    z: 0.0
  background-color: 1073741824 # ARGB int (0x40000000 default, 0 transparent)
  text-opacity: 255 # 0..255
  line-width: 200 # pixels
  shadow: false
  see-through: false
  default-background: false
```

## Templates & Built-in Placeholders
- Tags: `<ph:key>`, `<ph_raw:key>` (allows MiniMessage/legacy in output), `<icon:alias>`, `<anim:id>`, `<cond:expr>...</cond>`, `<fallback>...</fallback>`.
- `%key%` is automatically normalized to `<ph:key>`.
- Built-in placeholders: `player_name`, `player`, `player_uuid`, `online`, `ping`, `world`, `health`, `max_health`, `level`, `x`, `y`, `z`.
- If **PlaceholderAPI** is installed, any unknown placeholder is delegated to PlaceholderAPI automatically.

## Commands & Permissions
Root command: `/placard` (alias `/plcd`, permission `placard.command`).

| Command | Permission | Description |
| --- | --- | --- |
| `/placard reload` | `placard.command.reload` | Validate and reload all configs |
| `/placard profile <id\|reset>` | `placard.command.profile` | Override or reset your active profile |
| `/placard toggle <surface>` | `placard.command.toggle` | Toggle a surface (`nametag`, `belowname`, `hologram`, `sidebar`, `tablist`, `bossbar`) |
| `/placard preview <template>` | `placard.command.preview` | Preview a MiniMessage template in chat |
| `/placard icon list\|preview <alias>` | `placard.command.icon` | List or preview configured icons |
| `/placard import <source>` | `placard.command.import` | Import configs from `tab`, `featherboard`, `decentholograms`, or `fancyholograms` |
| `/placard hologram list\|create\|edit\|remove` | `placard.command.hologram` | Create, edit lines/style, move, teleport, or remove holograms |
| `/placard dump` | `placard.command.dump` | Print runtime version, modules, and counts |
| `/placard debug` | `placard.command.debug` | Toggle runtime debug mode |

## Importing From Other Plugins
Run `/placard import <tab|featherboard|decentholograms|fancyholograms>` to convert existing configs into `profiles/imported_<source>.yml`, `holograms/*.yml`, and `animations.yml` without overwriting `default.yml`. Unsupported features (such as TAB `global-playerlist`/`ping-spoof`, DecentHolograms multi-page/icon lines, or FancyHolograms `ITEM`/`BLOCK` types) are skipped and reported as warnings.
