import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.util.concurrent.TimeUnit

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.shadow) apply false
}

allprojects {
    group = "cc.fraio"
    version = "1.2.1"

    repositories {
        maven("https://repo.papermc.io/repository/maven-public/")
        mavenCentral {
            mavenContent {
                releasesOnly()
            }
        }
        maven("https://repo.codemc.io/repository/maven-releases/")
        maven("https://repo.extendedclip.com/content/repositories/placeholderapi/")
    }
}

subprojects {
    apply(plugin = "org.jetbrains.kotlin.jvm")

    extensions.configure<JavaPluginExtension> {
        // Compile against Java 21 bytecode so a single jar runs on both 1.21.11 (Java 21) and 26.x (Java 25+).
        val toolchainVersion = (findProperty("placard.javaToolchain") as String?)?.toIntOrNull() ?: 25
        toolchain.languageVersion.set(JavaLanguageVersion.of(toolchainVersion))
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    tasks.withType<JavaCompile>().configureEach {
        options.release.set(21)
        options.encoding = "UTF-8"
    }

    tasks.withType<KotlinCompile>().configureEach {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_21)
            freeCompilerArgs.add("-jvm-default=no-compatibility")
        }
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
    }

    configurations.configureEach {
        resolutionStrategy.cacheChangingModulesFor(24, TimeUnit.HOURS)
    }
}
