plugins {
    alias(libs.plugins.shadow)
}

dependencies {
    compileOnly(libs.velocity.api)
    implementation(libs.kotlin.stdlib)
    implementation(libs.configurate.yaml)

    testImplementation(libs.velocity.api)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.processResources {
    val props = mapOf("version" to project.version.toString())
    inputs.properties(props)
    filesMatching("velocity-plugin.json") {
        expand(props)
    }
}

tasks.shadowJar {
    archiveBaseName.set("placard-velocity")
    archiveClassifier.set("")

    relocate("org.spongepowered.configurate", "cc.fraio.placard.velocity.libs.configurate")
    relocate("org.yaml.snakeyaml", "cc.fraio.placard.velocity.libs.snakeyaml")
    relocate("io.leangen.geantyref", "cc.fraio.placard.velocity.libs.geantyref")
    relocate("kotlin", "cc.fraio.placard.velocity.libs.kotlin")
    mergeServiceFiles()
}

tasks.build {
    dependsOn(tasks.shadowJar)
}
