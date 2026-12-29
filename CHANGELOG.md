# Changelog

All notable changes to Placard are documented in this file.

## [1.7.3]

### Fixed
- **PacketEvents**: Routed component-bearing outbound packets (`PLAYER_LIST_HEADER_AND_FOOTER`, `PLAYER_INFO_UPDATE`, `SCOREBOARD_OBJECTIVE`, `UPDATE_SCORE`, `TEAMS`, `BOSS_BAR`, `ENTITY_METADATA`) through the full Netty pipeline (`sendPacket`) instead of `sendPacketSilently` so third-party packet encoders such as CraftEngine can intercept and rewrite tags like `<image:...>` across tablist and all other surfaces, while keeping structural non-text packets silent to prevent hook feedback loops (#1, reported by @featxeven).
- **Core & PlaceholderAPI**: Moved untrusted legacy color (`&`/`§`) escaping and conversion from `PlaceholderApiHook` into `TemplateTagResolver.resolvePlaceholder` so `<ph_raw:...>` preserves MiniMessage markup alongside legacy codes and `formatting.legacy-ampersand: false` is respected without weakening MiniMessage injection protection for `<ph:...>`.
- **Template Engine**: Made `PH_TAG_REGEX`, `ANIM_TAG_REGEX`, `INLINE_PH`, and `expandIconSource` case-insensitive so uppercase `<PH:...>` / `<ANIM:...>` tags are properly tracked per viewer in memoization instead of being cached globally.

## [1.7.2]

### Fixed
- **Core & Paper Lifecycle**:
  - Reordered `PlacardPlugin.onQuit` to evict `PacketEventsBackend.userCache` *after* `engine.handleViewerQuit` (fixing permanent per-quit `User`/Netty channel leak) and marked all registered surfaces dirty on `onWorldChange`.
  - Added region-safe per-player PlaceholderAPI & permission snapshot refresh on Paper/Folia entity ticks so async batch caches (`TablistBatchCache`, `ScoreObjectiveBatchCache`) no longer freeze PAPI values or break `<cond:permission:...>` from Tick 2 onward.
  - Staged `PlacardEngine.handleViewerJoin` until async storage completes (`onViewerJoin` before `reevaluateProfile`), ran `modules.reloadAll()` before scheduling `reevaluateProfile`, added `unregisterSurfaceConfigParser`, and standardized all 6 `*Module.disable()` methods to unregister listeners/surfaces/parsers before `cleanupAll()`.
  - Fixed `TemplateEngine.resolveSubject` so disconnected `targetUuid` never falls back to `context.viewer`, and fixed `DisplayMetadata.textDisplay` to always emit metadata index 8 (`IntVal(8, 0)`) when `interpolationDuration > 0`.
- **Hologram**: Hardened `onInteractEntity` with `isSurfaceEnabled`, `supportsDisplayEntities`, world, and `clickDistance` checks on the player thread before consuming cooldown; fixed `HologramRenderer` `AtomicLong`+`compute` cache race and empty-page blanking; fixed per-popup world expiry, `MAX_POPUPS_PER_VIEWER` cap, and uncached popup rendering; fixed `hitDistance` pre-filter, `NaN`/non-unit raycast guards, and hover built-in actions.
- **Tablist**: Fixed `TabLayoutRenderer.syncHiddenRealPlayers` offline UUID leak and rejoin re-hiding; fixed `ROWS` `visualIndex` bijection for ragged `slotCount` (`1..80`); fixed header/footer & format/sort transition resets; replaced `pending.clear()` with element-wise draining + `markDirty`; used `markStale()` instead of `invalidateBatches()` in `onProfileChange`; added per-key async rebuild gating and immutable generation-checked publication in `TablistBatchCache`; disabled playerlist objective while a custom `TabLayout` is active.
- **Nametag**: Added synchronous Netty `knownIds` tracking and coalesced `NametagPacketInbox` to eliminate same-tick spawn/destroy/passengers drops; removed buggy `setPassengers` from `destroyTag`; derived team names strictly from `entry.entityId` and enforced `target.entityId == entry.entityId`; reset `26.2+` `minecraft:name_tag_distance` on same-target respawn; added `lastWorld` tracking and multi-profile/mixed-capability `NametagRenderCache`.
- **Belowname, Bossbar & Sidebar**: Sent `Component.empty()` as Belowname `displayName` on 1.20.3+ `fixed:`/`fancy-display` (fixing `"20 HP HP"` duplicate labels); enforced descending Bossbar `priority` order on visibility changes and improved `parseProgress` (`"50%"`, integer percent scale, `NaN`, `0f`/`1f` epsilon); made Sidebar/Belowname/Tablist external conflict hooks lock-free on Netty I/O; reduced Sidebar dynamic `fixed:` updates from 16 packets to 1; guarded empty `SidebarConfig` fallback.

### Refactored & Performance
- Extracted shared `ScoreNumberFormatParser`, `ScoreObjectiveBatchCache`, and `ScoreboardObjectiveRenderer` into `placard-core` (deleting duplicated `BelownameBatchCache.kt` and `TabObjectiveBatchCache.kt` and 3× `fastPlainText` copies).
- Added `<icon:...>` / head-icon memoization in `TemplateEngine` (`(subjectUuid, skinState, icons.version)`) so default `<icon:self_head>` configs no longer bypass memoization.
- Decomposed large surface files while preserving 100% of public APIs: `HologramSurface.kt` (1,049L → 540L across 6 files), `TablistSurface.kt` (590L → 229L) & `TabLayoutRenderer.kt` (501L → 340L across 6 files), and `NametagSurface.kt` (505L → 416L across 6 files with primitive `IntArray` `NametagTrackedStore`).
- Added regression test coverage across all 6 surface modules.

## [1.7.1]

### Fixed
- **Core & Text**: Preserved nested styled children in `<scroll>` when text fits within width, handled unspaced `&&`/`||` after `>` in `TemplateSegmentParser`, avoided corrupting `%key%` inside `<cond:...>` headers, made dynamic animation detection case-insensitive, fixed `ViewerRegistryImpl` snapshot races and `PlaceholderRegistryImpl` synchronization, guarded async join settings loading against early overrides, escaped YAML fields in `ConfigMigrator`, and enforced `isValidProfileId` on profile deletion.
- **PacketEvents**: Uninstalled existing hooks before re-installing to prevent duplicate listeners, and restricted `clientVersionLookup` to `BlockStateVal` metadata entries.
- **Holograms**: Reset `lastPos`/`lastRegistryVersion` when disabled or empty, destroyed active popups on world change, removed dead `lastHoverRegistryVersion`, always emitted rotation quaternions for spinning attachments, reset interpolation indices on in-place attachment style updates, and called `renderer.clearCaches()` in `cleanupAll()`.
- **Surfaces & Caches**: Routed `NametagSurface.onEntitySpawn` through the player thread to prevent destroy+spawn races, hid vanilla tags in `DISPLAY` mode while invisible/spectating/sneaking, incremented `generation` in `markStale()` across `BelownameBatchCache`, `TabObjectiveBatchCache`, and `TablistBatchCache`, marked `layoutState`/`active` `@Volatile`, preserved non-viewer hidden player IDs in `TabLayoutRenderer`, checked value equality for dynamic bossbar fields, and cleared per-viewer config caches on reload.
- **Paper & Velocity**: Rescheduled per-player timers when `surfaceIntervalsTicks` changes on reload, captured player snapshots before `handlePlayerClick`, cleared `viewerPositions` on disable, fixed `hologram.already-exists` → `hologram.exists`, skipped redundant writes in `updateHologram` when unchanged, capped `addpage` at 32 pages, checked `popupHandler` availability before confirming `/placard popup`, synchronized `saveMaintenanceFlag()` and `VelocityBridge` broadcasts, and stopped silently toggling maintenance on unknown arguments.

### Performance
- Cached `parseLines` results by reference, computed hologram look vectors only when enabled, used GCD timer periods per player, prefiltered `PLAYER_INFO_UPDATE` packets by `ADD_PLAYER` bit before decoding, added a stationary-viewer fast-path and page-line substitution cache in `HologramSurface`, skipped redundant numeric parsing in `ConditionRegistryImpl`, and cached `legacyCtx` in Paper & Velocity MOTD renderers.
- Updated `docs/images/benchmark.svg` and `README.md` with `v1.7.1` results: **`1.29 ms`** wall tick (`2.6%` budget) / **`5.37 ms`** total CPU at 500 viewers (20 Hz), **`5.26 ms`** wall tick (`10.5%` budget) / **`32.4 MB`** heap at 5,000 viewers (20 Hz), and live Folia `26.3` 500-bot comparison vs TAB.

## [1.7.0]

### Added
- **Per-viewer paged holograms**: Added `HologramPage`, `pages:`, `[next_page]` / `[prev_page]` / `[page]` actions, `<ph:holo_page>` / `<ph:holo_pages>` placeholders, and `addpage` / `removepage` hologram edit commands.
- **Packet-based floating popups**: Added `PopupSpec`, `Placard.spawnPopup`, `/placard popup`, and `[popup]` hologram click action with localized `en.yml` / `tr.yml` messages (`config-version: 7`).
- Rewrote `README.md` to be concise and consistent across all surfaces and APIs.

## [1.6.1]

### Fixed
- Wired hologram look-vector raycasting, centered spinning block displays, updated 3D attachments in place on style changes, fixed `viewRange` resets, hardened `<cond>` / `<scroll>` / `<anim_gradient>` and `ConfigMigrator`, added `TablistModule.disable()` `cleanupAll()`, fixed `NametagSurface` respawn/TEAM sneak handling, used local Folia tick counters and `Locale.ROOT` TPS formatting, and added Velocity `HttpClient.close()` + hex support.

## [1.6.0]

### Added
- **Unified 3D hologram displays**: Inline `[item:...]` and `[block:...]` attachments inside text holograms with configurable `scale=` and `spin=`.
- **Built-in animation tags**: Zero-config `<scroll>` and `<anim_gradient>` tags alongside `animations.yml`.
- **Admin commands**: Added `/placard hologram clone`, clickable `[TP]` actions, and `/placard profile list`.
- Integrated Comet CI release workflow (`placard-velocity` + Paper jars).

## [1.5.1]

### Fixed
- Fixed `meta:` condition operator parsing in `BuiltinConditions` so `meta:key==value` and `meta:key!=value` evaluate properly alongside `meta:key=value`, and added `BuiltinConditionsTest`.
- Masked `UPDATE_LIST_ORDER` in `PacketEventsTabPackets.sendPlayerInfoBatch` for pre-`1.21.2` clients.
- Replaced regex scanning in `ProxyBridgeHook.detectProxyMode()` with real Configurate YAML parsing of `paper-global.yml` (`proxies.velocity.enabled`) to prevent false positives on standalone servers.
- Hardened `PlacardVelocityPlugin` library downloads to always close non-200 HTTP streams and clean up partial `.part` files on failure, and added clean `ProxyShutdownEvent` task cancellation + channel unregister in `VelocityBridge`.
- Supported `type: head` fallback text in `placard-velocity` `icons.yml` for full parity with Paper's `icons.yml`, and made `VelocityMotdManager.setMaintenance` persist asynchronously.

### Performance
- Skipped `Array` + `Component.join` allocations in `NametagRenderCache.renderLines` on unchanged equal-value dynamic lines.
- Pre-cached `PlayerRankSnapshot.metaValues` in `LuckPermsHook` and precomputed `group.<name>` fallback permission strings in `BuiltinConditions`.
- Fast-pathed empty templates (`""`) in `TemplateEngine`, checked snapshot cache before `activeEntityKeys` updates in `PlaceholderRegistryImpl`, avoided redundant CAS loops in `ViewerSessionImpl.markDirty`/`updateSurfaceBits`, eliminated duplicate `buildSignature()` calls in `VelocityBridge`, and avoided empty list allocations in `PacketEventsTabPackets.addFakeEntries`.

## [1.5.0]

### Added
- **Interactive Hologram Hover & Ranged Click**:
  - Added visual hover effects (`hover-scale`, `hover-lines`) that apply on look-at via zero-allocation ray–AABB detection and automatically revert when looking away, plus `hover-actions` and `hover-distance` (`0.5`–`32.0` blocks).
  - Added `click-distance` (`0.5`–`32.0` blocks) for ranged hover-click triggering alongside `Interaction` hitboxes (shared 250 ms cooldown prevents double-firing).
  - Added `[actionbar]` and `[sound]` built-in actions.
  - Added tab-completed `/placard hologram edit <id>` subcommands: `clickaction`, `clickdistance`, `hoveraction`, `hoverdistance`, `hoverscale`, and `hoverline` (with `en.yml` & `tr.yml` translations, `config-version: 5`).
- **Optional Tablist `player-format` & Complete Active YAML Templates**:
  - Leaving `player-format` empty or omitted in `tablist.yml` now leaves vanilla / external plugin tablist player names untouched while still applying header/footer and optional sorting.
  - Populated every modular surface YAML template (`nametag.yml`, `scoreboard.yml`, `tablist.yml`, `bossbar.yml`, `belowname.yml`) and `motd.yml` with all supported options as active keys (optional blocks set to `enabled: false`).

### Performance & Fixes
- Added `cleanupAll()` on `disable()` for `BelownameModule`, `BossbarModule`, and `NametagModule`.
- Added steady-state static fast-paths in `BelownameSurface` and `BossbarSurface` (zero `RenderContext` allocation on unchanged static entries) and deterministic `thenBy { it.id }` sorting in `BossbarConfig`.
- Updated `docs/images/benchmark.svg` with `v1.5.0` results (`1.48 ms` wall tick / `6.67 ms` total CPU at 500 viewers, 20 Hz — `73.3×` faster than `v0.5.2`).

## [1.4.0]

### Added
- **Modular configuration system (`use-new-config-system`) & automatic `.old/` migration**:
  - Folder-based profiles (`profiles/<name>/profile.yml` with `id`, `priority`, `condition` guide comments, and `surfaces:` enable/disable toggles + separate `scoreboard.yml`, `tablist.yml`, `nametag.yml`, `bossbar.yml`, `belowname.yml` files).
  - Redesigned sectioned `config.yml` (`schema-version: 4`: `general`, `formatting`, `modules`, `performance`), dedicated `database/` directory for SQLite files (`placard.db`, `-wal`, `-shm`), and `translations/` directory (`en.yml`, `tr.yml`).
  - Fresh installs start directly in the modular layout; legacy setups keep `use-new-config-system: false` and can opt in anytime to automatically back up all old files to `Placard/.old/<timestamp>/` and migrate losslessly.
- **100+ curated, version-annotated default icons** in `icons.yml` covering `1.21.9+` (HUD/GUI, economy, combat, tools, armor, utility, *The Copper Age*), `1.21.11+` (*Mounts of Mayhem*), `26.1+` (*Tiny Takeover*), `26.2+` (*Chaos Cubed*), and `26.4+` (*Deep Freeze*).
- **`/placard profile create <name>` & `/placard profile delete <name>`** commands with tab-completion, `placard.command.profile.manage` permission, path-traversal / reserved-name guards, and localized `en.yml` + `tr.yml` messages (`config-version: 4`).
- Updated `README.md`, `docs/configuration.md`, and `docs/sprite-head-cheatsheet.md`.

## [1.3.0]

### Added
- **Minecraft 26.4 support & MOTD `contact` (`status-contact-details`)**: Added optional `contact` field (`motd.yml` global, per-entry, and `maintenance-motd`) using Paper 26.4's `ServerListPingEvent#setContact(String)` via cached `MethodHandle` (zero overhead on 26.4+, automatic no-op on `1.21.11`–`26.3`).
- Updated PacketEvents dependency to `2.15.1` (required for Minecraft `26.4+`, backwards-compatible with `2.14.0+` on `1.21.11`–`26.3`) and verified `placard-velocity` on Velocity `4.4.1`.

### Performance & Fixes
- **Holograms**: Added `cleanupAll()` on `HologramModule.disable()` so virtual `TextDisplay` and `Interaction` entities are cleanly destroyed on disable; skipped `RenderContext` allocation on steady-state static holograms; skipped `Component.join` on equal dynamic lines; removed duplicate lock/map lookups in `tickLocked`; switched click cooldown to monotonic `System.nanoTime()`; replaced linear enum scans in `HologramRenderer.buildMetadata`.
- **Sidebar**: Fast-pathed static boards on steady-state ticks, reused `ScoreNumberFormat.Fixed`, tightened `===` reference checks, sorted board selection deterministically, and added `cleanupAll()` on `SidebarModule.disable()`.

## [1.2.2]

### Performance
- Reused persistent SQLite `PreparedStatement`s in `SqlitePlayerStorage`, pruned default-only rows instead of bloating `placard.db`, and returned `emptySet()` without splitting empty `disabled_surfaces`.
- Updated `PlaceholderApiHook` cache ticks in place on unchanged results (zero per-tick allocation), cached static zero-arg `Messages` components, cached the `MiniPlaceholders` global resolver, prebuilt all 8 `PacketEventsBossBarPackets` flag sets, fast-pathed single-frame `FrameAnimation`, and reused static hologram `Component`s across `/placard reload`.
- Short-circuited empty `HologramRegistryImpl` world/nearby queries without allocating `world.lowercase()`.

### Fixed
- Guarded `HologramRegistryImpl` spatial grid against extreme coordinates (`±30,000,000`) and sorted hologram/profile snapshots deterministically (`thenBy { it.id }`).
- Normalized `SkinResolver` cache/inflight keys case-insensitively, avoided UUID parse exceptions on player names, and validated Minecraft username characters in `PaperSkinLookupBackend` before blocking Mojang lookups.
- Fixed `ConditionExpressionParser` keyword boundaries next to `)` and `!` (e.g. `(world:lobby)and!sneaking`), supported `§#RRGGBB` in `LegacyToMiniMessage`, added GitHub Releases fallback in `UpdateChecker`, and sanitized FancyHolograms/DecentHolograms/FeatherBoard converter outputs (`GROUP` → `group:`).

## [1.2.1]

### Security & Fixes
- Guarded `ProxyBridgeHook` against spoofed `placard:bridge` plugin messages on standalone servers by only registering the bridge channel when Paper/Spigot proxy forwarding is enabled, and pre-cached per-server `PlaceholderValue`s on `NetworkSnapshot`.
- Marked LuckPerms `<ph:prefix>` and `<ph:suffix>` values as `trustedMiniMessage = true` so rank colors render automatically, and skipped unchanged viewer snapshots during `UserDataRecalculateEvent` / `GroupDataRecalculateEvent`.
- Added PaperMC mirror fallback and non-atomic move fallback to `PlacardVelocityPlugin` runtime library downloads, kept `VelocityBridge.lastSignature` in sync on `broadcastAll()`, and coalesced join/disconnect storms with a 250 ms debounce.
- Cached Folia `Bukkit.getTPS()` `UnsupportedOperationException` in `MotdManager` (zero per-ping exception overhead) and respected `hide-players: true` during maintenance mode.
- Added unit tests for `VelocityBridge` binary encoding and `ProxyBridgeHook` decoding.

## [1.2.0]

### Added
- **`placard-velocity` companion module** (`53 KB` jar with dynamic `PluginManager.addToClasspath` library loader):
  - Modern Velocity Proxy MOTD (`motd.yml` + `icons.yml`) with 1.21.9+ / 26.x atlas sprites, pixel-accurate `<center>`, vanilla-safe 16-color hover list, custom top-right version text, cached 64×64 PNG favicons (`motd-icons/`), maintenance mode with optional `block-join`, and `/vplacard [reload|maintenance]`.
  - Zero-config `placard:bridge` plugin messaging bridge (client-spoof protected) pushing live network counts to Paper/Folia backends without forcing central config management.
- **Paper/Folia Proxy Bridge Receiver** (`ProxyBridgeHook`): built-in `<ph:network_online>`, `<ph:network_max>`, `<ph:server>`, `<ph:server_online:<name>>` placeholders (with safe standalone fallbacks) and optional `server:<names>` condition.

## [1.1.0]

### Added
- **Native LuckPerms integration** (`LuckPermsHook`): cached per-player rank snapshots, built-in placeholders (`<ph:group>`, `<ph:primary_group>`, `<ph:prefix>`, `<ph:suffix>`, `<ph:group_weight>`, `<ph:meta:<key>>`), and instant `UserDataRecalculateEvent` / `GroupDataRecalculateEvent` profile re-evaluation and dirty marking.
- **Per-group condition system & group-weight sorting**: new built-in conditions `group:<names>`, `in_group:<names>`, `weight:<op|range>`, and `meta:<key>[=<value>]` (with automatic Bukkit `group.<name>` permission fallback when LuckPerms is absent), plus `TabSortMode.GROUP_WEIGHT`.
- **TAB layout & converter parity**: added `remaining-players-text`, `view-condition`, and `empty-slot-ping-value` aliases to `TabLayoutConfig`, mapped TAB `GROUPS:` sorting to `GROUP_WEIGHT`, and upgraded `/placard import tab` to generate dedicated per-group profiles (`imported_tab_<group>.yml`) from `groups.yml`.
- **Server List MOTD system** (`motd.yml`, disabled by default): weighted random multi-entry MOTDs, 1.21.9+ / 26.x native atlas sprite support (`<icon:...>` & `<sprite:atlas:sprite>`) with automatic pre-1.21.9 and player-head fallback, pixel-accurate `<center>` alignment, vanilla-safe hover player list, custom top-right version text (`force-show`), `hide-players`, `just-x-more`, cached 64×64 PNG icons (`motd-icons/`), and `/placard maintenance [on|off|toggle]`.

### Fixed
- Defaulted sprite and player head object components to `NamedTextColor.WHITE` in both in-game surfaces and MOTD so surrounding text colors never tint icons.

## [1.0.1]

### Performance
- Skipped idle player-timer ticks when no surface is due and no dirty flags are set, and guarded `ViewerSessionImpl.consumeDirty` against unnecessary atomic CAS writes.
- Sent Placard's own packets via `User.sendPacketSilently` and added fast `packetType` pre-checks in `PacketEventsBackend` hooks to avoid self-reentry and per-packet overhead.
- Polled `ThreadAffinity.ENTITY` placeholders lazily (only after first use, reset on `/placard reload`), cached `player_name`/`world` placeholder values, and read `ping` from player snapshots.
- Eliminated per-spawn `scheduler.runPlayer` scheduling on new `NametagSurface.onEntitySpawn` targets, added reference-equality fast-paths in `TEAM` mode, removed `Pair` allocations in alphabetical tablist sorting, shared compiled header/footer templates on `TablistConfig`, and added fast `TextComponent` score/plain-text parsing in `BelownameBatchCache`, `TabObjectiveBatchCache`, and `BossbarSurface`.

### Fixed
- Routed `/placard profile` and `/placard toggle` through `PlacardEngine.setProfileOverride` / `setSurfaceEnabled` so command-triggered saves share the early-join `settingsLoaded` race guard.
- Cleared active entity placeholder tracking on `/placard reload` so removed placeholders stop being polled immediately.

## [1.0.0]

### Added
- `PlacardProvider` static entry point (`get()`, `getOrNull()`, `isLoaded()`) alongside Bukkit `ServicesManager`.
- `TemplateCompiler` exposed on `Placard.templates`, `Placard.currentTick()`, and runtime viewer controls (`setProfileOverride`, `setSurfaceEnabled`, `refreshViewer`) with ephemeral (`persist = false`) vs persistent (`persist = true`) separation.
- Full Kotlin DSL builders in `placard-api` (`hologram`, `spriteIcon`, `headIcon`, `animation`, `placeholder`, `condition`, `action`, `profile`).
- `ConditionRegistry.parse(expression)` and `unregister` / `all` methods across all API registries.
- `Surface.onViewerRespawn(viewer)` lifecycle hook for re-spawning client-wiped entities after `PlayerRespawnEvent`.
- JitPack (`jitpack.yml`) + `maven-publish` sources JAR & POM metadata on `placard-api`, and GitHub Actions CI workflow.
- Comprehensive Developer API & Wiki guide in `docs/api-guide.md`.

### Performance
- Reduced 5,000-viewer heap usage by 39.2% (`68.5 MB → 41.6 MB`, `8.5 KB/player`) and 5,000-viewer surface CPU by 45% by inlining `AttachedNametag` into `TrackedTarget`, sharing nametag team names on `TargetRenderSlot`, making `TabState.layoutState` lazy, caching `BossbarConfig` by reference, and short-circuiting empty `HologramSurface` ticks.
- Worst-case 500-viewer Folia benchmark (10,000 active dynamic hologram pairs + 10,000 nametags @ 20 Hz): `2.94 ms` wall tick (`36.9×` faster than `v0.5.2`, `5.9%` of 50 ms budget).

### Fixed
- **Respawn**: Same-world `PlayerRespawnEvent` now cleanly re-spawns client-wiped holograms and nametag displays.
- **Nametag**: Captured join-window `SPAWN_ENTITY` packets during async SQLite load, pruned cross-world ghost nametags on dimension switch, cleaned up respawned/reused entity IDs, and eliminated the `NametagRenderCache` quit memory leak.
- **Hologram**: Set `TextDisplay` `viewRange` metadata for holograms with `view-distance > 64`, fixed click interaction hitbox resizing on scale/line edits, and guarded the spatial grid against non-finite coordinates and cell span overflow.
- **Tablist**: Prevented `< 1.21.2` legacy sort teams from clobbering `NametagTeams`, omitted `UPDATE_LIST_ORDER` on pre-1.21.2 clients in `addFakeEntries`, bounded `pendingResync`, and ignored non-viewer NPCs in normal mode.
- **Belowname & Security**: Reset `buildingBatch` on async scheduling failure, shared ReDoS step budget across `BoundedCharSequence.subSequence`, and evicted stale PacketEvents `User` entries on join.

## [0.9.6]

### Fixed
- Guarded early-quit `PlayerSettings` save against overwriting database values before async load completes and isolated surface lifecycle hooks.
- Deleted `.yaml` hologram files alongside `.yml`, sanitized YAML hologram style values, and sorted profile/hologram file loads deterministically.
- Bounded `PlaceholderApiHook` caches and reused legacy-colored PAPI values without per-tick re-escaping.
- Fixed `/placard hologram <id> style background default`, legacy tablist sort-team swap collisions, custom tab layout `PLACEHOLDER` sorting, and `ConverterYaml.uniqueTargetPath` truncation loop.

## [0.9.5]

### Fixed
- Added recursion depth caps to animation resolution (`MAX_ANIM_DEPTH = 4`) and conditional template parsing (`MAX_SEGMENT_DEPTH = 16`).
- Synchronized atomic `PlacardEngine.reload()`, added per-board/per-bar `enabled: false` support, and optimized `SidebarSurface`, `BossbarSurface`, and `BelownameBatchCache`.

## [0.9.4]

### Security
- Added per-viewer hologram click cooldown (250 ms), command placeholder sanitization and control-character rejection, ReDoS step cap (4,096 steps) on regex conditions, and `/placard preview` input length cap (512 chars).

## [0.9.0] – [0.9.3]

### Added
- Tablist `playerlist-objective` (slot `0`, `INTEGER` / `HEARTS`, `fancy-value`, `O(N)` batching).
- Tablist custom multi-layout grids (`COLUMNS` / `ROWS`, fixed slots, skins, dynamic player groups, `overflow-text`, `UPDATE_LISTED` hiding/restoring).
- Live-server optimizations: PacketEvents `User` cache, per-tick PAPI memoization, zero-allocation `player.x/y/z` snapshots, and SQLite WAL `synchronous=NORMAL`.
