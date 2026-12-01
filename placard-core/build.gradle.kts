dependencies {
    api(project(":placard-api"))
    compileOnly(libs.adventure.api)
    compileOnly(libs.adventure.minimessage)
    api(libs.configurate.yaml)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.mockk)
    testImplementation(libs.adventure.api)
    testImplementation(libs.adventure.minimessage)
}
