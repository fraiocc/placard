plugins {
    alias(libs.plugins.shadow)
}

dependencies {
    implementation(project(":placard-api"))
    implementation(project(":placard-core"))
    implementation(project(":placard-packets-packetevents"))
    implementation(project(":placard-surface-nametag"))
    implementation(project(":placard-surface-hologram"))
    implementation(project(":placard-surface-sidebar"))
    implementation(project(":placard-surface-tablist"))
    implementation(project(":placard-surface-bossbar"))
    implementation(project(":placard-surface-belowname"))

    compileOnly(libs.paper.api)
    compileOnly(libs.sqlite.jdbc)
    compileOnly(libs.placeholderapi)
    compileOnly(libs.miniplaceholders)
    compileOnly(libs.luckperms)
    implementation(libs.bstats.bukkit)

    testImplementation(libs.paper.api)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.processResources {
    val props = mapOf("version" to project.version.toString())
    inputs.properties(props)
    filesMatching("paper-plugin.yml") {
        expand(props)
    }
}

tasks.shadowJar {
    archiveBaseName.set("placard")
    archiveClassifier.set("")

    dependencies {
        exclude(dependency("org.jetbrains.kotlin:.*"))
        exclude(dependency("org.jetbrains:annotations"))
        exclude(dependency("org.spongepowered:.*"))
        exclude(dependency("org.yaml:snakeyaml"))
        exclude(dependency("io.leangen.geantyref:.*"))
        exclude(dependency("net.kyori:option"))
    }

    relocate("org.bstats", "cc.fraio.placard.libs.bstats")
    mergeServiceFiles()
}

tasks.build {
    dependsOn(tasks.shadowJar)
}
