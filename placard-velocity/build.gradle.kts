dependencies {
    compileOnly(libs.velocity.api)
    compileOnly(libs.kotlin.stdlib)
    compileOnly(libs.configurate.yaml)

    testImplementation(libs.velocity.api)
    testImplementation(libs.kotlin.stdlib)
    testImplementation(libs.configurate.yaml)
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

tasks.jar {
    archiveBaseName.set("placard-velocity")
}
