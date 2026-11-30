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

## Previewing In-Game
- `/placard icon list`
- `/placard icon preview <alias>`
- `/placard preview <template>`
