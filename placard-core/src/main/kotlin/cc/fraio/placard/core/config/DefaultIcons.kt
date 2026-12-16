package cc.fraio.placard.core.config

internal object DefaultIcons {
    fun yaml(): String = """
        # Placard Icon Registry
        # Usage in any template: <icon:alias>
        # Native atlas sprites & player heads require Minecraft 1.21.9+ clients.
        # Older clients automatically receive each icon's fallback text.
        icons:
          # ==========================================
          # Player Heads (1.21.9+)
          # ==========================================
          self_head:
            type: head
            source: "<ph:player_name>"
            hat: true
            fallback: "<gray>[H]</gray>"

          # ==========================================
          # HUD & GUI Icons (minecraft:gui — 1.21.9+)
          # ==========================================
          heart:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:hud/heart/full"
            fallback: "<red>♥</red>"
          heart_hardcore:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:hud/heart/hardcore_full"
            fallback: "<dark_red>♥</dark_red>"
          heart_half:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:hud/heart/half"
            fallback: "<red>♡</red>"
          heart_wither:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:hud/heart/withered_full"
            fallback: "<dark_gray>♥</dark_gray>"
          heart_poison:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:hud/heart/poisoned_full"
            fallback: "<green>♥</green>"
          heart_frozen:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:hud/heart/frozen_full"
            fallback: "<aqua>♥</aqua>"
          armor:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:hud/armor_full"
            fallback: "<gray>⛨</gray>"
          armor_half:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:hud/armor_half"
            fallback: "<gray>⛨</gray>"
          food:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:hud/food_full"
            fallback: "<gold>🍖</gold>"
          food_half:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:hud/food_half"
            fallback: "<gold>🍖</gold>"
          air:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:hud/air"
            fallback: "<aqua>○</aqua>"
          ping_5:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:icon/ping_5"
            fallback: "<green>▂▄▆█</green>"
          ping_4:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:icon/ping_4"
            fallback: "<green>▂▄▆</green>"
          ping_3:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:icon/ping_3"
            fallback: "<yellow>▂▄</yellow>"
          ping_2:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:icon/ping_2"
            fallback: "<gold>▂</gold>"
          ping_1:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:icon/ping_1"
            fallback: "<red>▂</red>"
          checkmark:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:icon/checkmark"
            fallback: "<green>✔</green>"
          cross:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:icon/cross"
            fallback: "<red>✘</red>"
          info:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:icon/info"
            fallback: "<aqua>ℹ</aqua>"
          search:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:icon/search"
            fallback: "<gray>?</gray>"
          link:
            type: sprite
            atlas: "minecraft:gui"
            sprite: "minecraft:icon/link"
            fallback: "<aqua>⛓</aqua>"

          # ==========================================
          # Economy & Valuables (1.21.9+)
          # ==========================================
          coin:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/gold_nugget"
            fallback: "<gold>[C]</gold>"
          gold_ingot:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/gold_ingot"
            fallback: "<gold>◆</gold>"
          iron_ingot:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/iron_ingot"
            fallback: "<white>◆</white>"
          copper_ingot:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/copper_ingot"
            fallback: "<#d97a4a>◆</#d97a4a>"
          diamond:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/diamond"
            fallback: "<aqua>◆</aqua>"
          emerald:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/emerald"
            fallback: "<green>◆</green>"
          netherite_ingot:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/netherite_ingot"
            fallback: "<dark_gray>◆</dark_gray>"
          amethyst:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/amethyst_shard"
            fallback: "<light_purple>◆</light_purple>"
          nether_star:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/nether_star"
            fallback: "<yellow>★</yellow>"
          prismarine:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/prismarine_shard"
            fallback: "<dark_aqua>◆</dark_aqua>"
          echo_shard:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/echo_shard"
            fallback: "<dark_aqua>✦</dark_aqua>"
          lapis:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/lapis_lazuli"
            fallback: "<blue>◆</blue>"
          redstone:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/redstone"
            fallback: "<red>●</red>"
          quartz:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/quartz"
            fallback: "<white>◇</white>"
          coal:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/coal"
            fallback: "<dark_gray>●</dark_gray>"
          xp_bottle:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/experience_bottle"
            fallback: "<green>✦</green>"

          # ==========================================
          # Combat, PvP & Tools (1.21.9+)
          # ==========================================
          sword:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/diamond_sword"
            fallback: "<aqua>⚔</aqua>"
          netherite_sword:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/netherite_sword"
            fallback: "<dark_gray>⚔</dark_gray>"
          gold_sword:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/golden_sword"
            fallback: "<gold>⚔</gold>"
          iron_sword:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/iron_sword"
            fallback: "<white>⚔</white>"
          bow:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/bow"
            fallback: "<gold>🏹</gold>"
          crossbow:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/crossbow_standby"
            fallback: "<gold>🏹</gold>"
          trident:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/trident"
            fallback: "<aqua>🔱</aqua>"
          mace:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/mace"
            fallback: "<gray>⚒</gray>"
          axe:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/diamond_axe"
            fallback: "<aqua>🪓</aqua>"
          pickaxe:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/diamond_pickaxe"
            fallback: "<aqua>⛏</aqua>"
          shovel:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/diamond_shovel"
            fallback: "<aqua>⛁</aqua>"
          hoe:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/diamond_hoe"
            fallback: "<aqua>⚶</aqua>"
          fishing_rod:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/fishing_rod"
            fallback: "<aqua>🎣</aqua>"
          flint_and_steel:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/flint_and_steel"
            fallback: "<gold>🔥</gold>"
          shears:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/shears"
            fallback: "<gray>✂</gray>"
          totem:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/totem_of_undying"
            fallback: "<yellow>✦</yellow>"
          ender_pearl:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/ender_pearl"
            fallback: "<dark_aqua>●</dark_aqua>"
          ender_eye:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/ender_eye"
            fallback: "<green>◉</green>"
          fire_charge:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/fire_charge"
            fallback: "<gold>🔥</gold>"
          wind_charge:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/wind_charge"
            fallback: "<white>◎</white>"

          # ==========================================
          # Ranks, Armor & Badges (1.21.9+)
          # ==========================================
          crown:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/golden_helmet"
            fallback: "<gold>♛</gold>"
          diamond_helmet:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/diamond_helmet"
            fallback: "<aqua>⛨</aqua>"
          netherite_helmet:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/netherite_helmet"
            fallback: "<dark_gray>⛨</dark_gray>"
          diamond_chestplate:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/diamond_chestplate"
            fallback: "<aqua>⛨</aqua>"
          netherite_chestplate:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/netherite_chestplate"
            fallback: "<dark_gray>⛨</dark_gray>"
          elytra:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/elytra"
            fallback: "<gray>✦</gray>"

          # ==========================================
          # World, Utility & Food (1.21.9+)
          # ==========================================
          compass:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/compass_16"
            fallback: "<red>⌖</red>"
          recovery_compass:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/recovery_compass_16"
            fallback: "<dark_aqua>⌖</dark_aqua>"
          clock:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/clock_00"
            fallback: "<yellow>⌚</yellow>"
          map:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/filled_map"
            fallback: "<yellow>🗺</yellow>"
          book:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/book"
            fallback: "<gold>📖</gold>"
          enchanted_book:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/enchanted_book"
            fallback: "<light_purple>📖</light_purple>"
          writable_book:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/writable_book"
            fallback: "<white>✎</white>"
          name_tag:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/name_tag"
            fallback: "<gray>🏷</gray>"
          spyglass:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/spyglass"
            fallback: "<gold>◎</gold>"
          lantern:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/lantern"
            fallback: "<gold>❖</gold>"
          soul_lantern:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/soul_lantern"
            fallback: "<aqua>❖</aqua>"
          bell:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/bell"
            fallback: "<yellow>🔔</yellow>"
          campfire:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/campfire"
            fallback: "<gold>🔥</gold>"
          soul_campfire:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/soul_campfire"
            fallback: "<aqua>🔥</aqua>"
          key:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/trial_key"
            fallback: "<gold>🔑</gold>"
          ominous_key:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/ominous_trial_key"
            fallback: "<dark_aqua>🔑</dark_aqua>"
          music_disc:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/music_disc_cat"
            fallback: "<green>♪</green>"
          apple:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/apple"
            fallback: "<red>●</red>"
          golden_apple:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/golden_apple"
            fallback: "<gold>●</gold>"
          bread:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/bread"
            fallback: "<gold>🍞</gold>"
          steak:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/cooked_beef"
            fallback: "<red>🍖</red>"
          cake:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/cake"
            fallback: "<white>🎂</white>"
          water_bucket:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/water_bucket"
            fallback: "<blue>🪣</blue>"
          lava_bucket:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/lava_bucket"
            fallback: "<gold>🪣</gold>"
          feather:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/feather"
            fallback: "<white>🪶</white>"
          blaze_rod:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/blaze_rod"
            fallback: "<gold>⚡</gold>"
          breeze_rod:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/breeze_rod"
            fallback: "<aqua>⚡</aqua>"
          bone:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/bone"
            fallback: "<white>☠</white>"

          # ==========================================
          # The Copper Age (1.21.9+)
          # ==========================================
          copper_nugget:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/copper_nugget"
            fallback: "<#d97a4a>[Cu]</#d97a4a>"
          copper_sword:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/copper_sword"
            fallback: "<#d97a4a>⚔</#d97a4a>"
          copper_pickaxe:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/copper_pickaxe"
            fallback: "<#d97a4a>⛏</#d97a4a>"
          copper_helmet:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/copper_helmet"
            fallback: "<#d97a4a>⛨</#d97a4a>"
          copper_lantern:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/copper_lantern"
            fallback: "<#d97a4a>❖</#d97a4a>"
          copper_torch:
            type: sprite
            atlas: "minecraft:blocks"
            sprite: "minecraft:block/copper_torch"
            fallback: "<#6ad19b>🕯</#6ad19b>"

          # ==========================================
          # Mounts of Mayhem (1.21.11+)
          # Works on 1.21.11 - 26.x clients; older clients show fallback
          # ==========================================
          diamond_spear:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/diamond_spear"
            fallback: "<aqua>⤢</aqua>"
          netherite_spear:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/netherite_spear"
            fallback: "<dark_gray>⤢</dark_gray>"
          golden_spear:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/golden_spear"
            fallback: "<gold>⤢</gold>"
          iron_spear:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/iron_spear"
            fallback: "<white>⤢</white>"
          copper_spear:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/copper_spear"
            fallback: "<#d97a4a>⤢</#d97a4a>"
          diamond_nautilus_armor:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/diamond_nautilus_armor"
            fallback: "<aqua>🐚</aqua>"
          netherite_nautilus_armor:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/netherite_nautilus_armor"
            fallback: "<dark_gray>🐚</dark_gray>"
          netherite_horse_armor:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/netherite_horse_armor"
            fallback: "<dark_gray>⛨</dark_gray>"
          nautilus_shell:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/nautilus_shell"
            fallback: "<white>🐚</white>"

          # ==========================================
          # Tiny Takeover (26.1+)
          # Works on 26.1 - 26.x clients; older clients show fallback
          # ==========================================
          golden_dandelion:
            type: sprite
            atlas: "minecraft:blocks"
            sprite: "minecraft:block/golden_dandelion"
            fallback: "<gold>✿</gold>"

          # ==========================================
          # Chaos Cubed (26.2+)
          # Works on 26.2 - 26.x clients; older clients show fallback
          # ==========================================
          sulfur_cube_bucket:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/sulfur_cube_bucket"
            fallback: "<yellow>🪣</yellow>"
          disc_bounce:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/music_disc_bounce"
            fallback: "<yellow>♪</yellow>"
          sulfur:
            type: sprite
            atlas: "minecraft:blocks"
            sprite: "minecraft:block/sulfur"
            fallback: "<yellow>■</yellow>"
          cinnabar:
            type: sprite
            atlas: "minecraft:blocks"
            sprite: "minecraft:block/cinnabar"
            fallback: "<red>■</red>"
          sulfur_spike:
            type: sprite
            atlas: "minecraft:blocks"
            sprite: "minecraft:block/sulfur_spike"
            fallback: "<yellow>▲</yellow>"

          # ==========================================
          # Deep Freeze (26.4+)
          # Works on 26.4+ clients; older clients show fallback
          # ==========================================
          disc_flurry:
            type: sprite
            atlas: "minecraft:items"
            sprite: "minecraft:item/music_disc_flurry"
            fallback: "<aqua>♪</aqua>"
          icicle:
            type: sprite
            atlas: "minecraft:blocks"
            sprite: "minecraft:block/icicle"
            fallback: "<aqua>▼</aqua>"
          ice_crystal:
            type: sprite
            atlas: "minecraft:blocks"
            sprite: "minecraft:block/ice_crystal"
            fallback: "<aqua>❄</aqua>"
          brittle_ice:
            type: sprite
            atlas: "minecraft:blocks"
            sprite: "minecraft:block/brittle_ice"
            fallback: "<aqua>■</aqua>"
          soulshale:
            type: sprite
            atlas: "minecraft:blocks"
            sprite: "minecraft:block/chiseled_soulshale"
            fallback: "<dark_aqua>■</dark_aqua>"
    """.trimIndent() + "\n"
}
