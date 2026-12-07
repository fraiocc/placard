plugins {
    `maven-publish`
}

dependencies {
    compileOnly(libs.adventure.api)
    compileOnly(libs.adventure.minimessage)
}

java {
    withSourcesJar()
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            artifactId = "placard-api"

            pom {
                name.set("Placard API")
                description.set("Zero-NMS packet display API for Paper, Purpur, and Folia.")
                url.set("https://github.com/fraiocc/placard")
                licenses {
                    license {
                        name.set("GNU Lesser General Public License v3.0")
                        url.set("https://www.gnu.org/licenses/lgpl-3.0.txt")
                    }
                }
                scm {
                    connection.set("scm:git:git://github.com/fraiocc/placard.git")
                    developerConnection.set("scm:git:ssh://github.com/fraiocc/placard.git")
                    url.set("https://github.com/fraiocc/placard")
                }
            }
        }
    }

    repositories {
        maven {
            name = "GitHubPackages"
            url = uri("https://maven.pkg.github.com/fraiocc/placard")
            credentials {
                username = System.getenv("GITHUB_ACTOR") ?: findProperty("gpr.user") as String?
                password = System.getenv("GITHUB_TOKEN") ?: findProperty("gpr.key") as String?
            }
        }
    }
}
