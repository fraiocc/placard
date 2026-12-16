# Sprite & Head Cheatsheet

Minecraft `1.21.9+` supports inline `ObjectComponent` rendering for atlas sprites and player heads.

## Built-in Tags
- `<icon:alias>`: Renders a configured sprite or head from `icons.yml`, or its `fallback` string for clients older than `1.21.9`.
- `<fallback>text</fallback>`: Shown only to clients that do not support object components.

## Sprite Example (`icons.yml`)
```yaml
icons:
  diamond:
    type: sprite
    atlas: "minecraft:items"
    sprite: "minecraft:item/diamond"
    fallback: "<aqua>[D]</aqua>"
```

Common vanilla atlases: `minecraft:items`, `minecraft:blocks`, `minecraft:gui`. Custom resource-pack namespaces are allowed.

## Head Example (`icons.yml`)
```yaml
icons:
  self_head:
    type: head
    source: "<ph:player_name>"
    hat: true
    fallback: "<gray>[H]</gray>"
```
`source` accepts a player name, UUID, or `<ph:player_name>`. Online player profiles resolve immediately; offline/external skins resolve asynchronously and display `head-loading-fallback` (`<gray>[?]</gray>` by default) until cached.

## Built-in Default Icons (`icons.yml`)
Placard ships with 100+ preconfigured vanilla icons grouped by client version support:
- **`1.21.9+`**: `self_head`, HUD/GUI icons (`heart`, `heart_hardcore`, `armor`, `food`, `ping_1`..`ping_5`, `checkmark`, `cross`, `info`), economy/valuables (`coin`, `diamond`, `emerald`, `nether_star`, ...), combat & tools (`sword`, `mace`, `trident`, `totem`, `wind_charge`, ...), ranks (`crown`, `elytra`), utility (`compass`, `clock`, `key`, ...), and *The Copper Age* (`copper_nugget`, `copper_sword`, `copper_lantern`, `copper_torch`).
- **`1.21.11+`** (*Mounts of Mayhem*): `diamond_spear`, `netherite_spear`, `golden_spear`, `iron_spear`, `copper_spear`, `diamond_nautilus_armor`, `netherite_nautilus_armor`, `netherite_horse_armor`, `nautilus_shell`.
- **`26.1+`** (*Tiny Takeover*): `golden_dandelion`.
- **`26.2+`** (*Chaos Cubed*): `sulfur_cube_bucket`, `disc_bounce`, `sulfur`, `cinnabar`, `sulfur_spike`.
- **`26.4+`** (*Deep Freeze*): `disc_flurry`, `icicle`, `ice_crystal`, `brittle_ice`, `soulshale`.

Clients older than the sprite's version automatically display its configured `fallback` text.

## Previewing In-Game
- `/placard icon list`
- `/placard icon preview <alias>`
- `/placard preview <template>`
