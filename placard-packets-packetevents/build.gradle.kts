dependencies {
    implementation(project(":placard-core"))
    compileOnly(libs.paper.api)
    compileOnly(libs.packetevents.spigot)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.mockk)
    testImplementation(libs.paper.api)
    testImplementation(libs.packetevents.spigot)
}
