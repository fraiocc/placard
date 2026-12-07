pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

rootProject.name = "placard"

include(
    "placard-api",
    "placard-core",
    "placard-packets-packetevents",
    "placard-surface-nametag",
    "placard-surface-hologram",
    "placard-surface-sidebar",
    "placard-surface-tablist",
    "placard-surface-bossbar",
    "placard-surface-belowname",
    "placard-paper",
    "placard-velocity",
)
