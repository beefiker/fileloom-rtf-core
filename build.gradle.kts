plugins {
    kotlin("jvm") version "2.2.10"
    `java-library`
    `maven-publish`
}

group = providers.gradleProperty("group").orNull ?: "dev.jaeyoung"
version = providers.gradleProperty("version").orNull ?: "0.1.0-SNAPSHOT"

description = "Fileloom Rich Text Format parsing core"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
    withSourcesJar()
    withJavadocJar()
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}

publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            from(components["java"])
            pom {
                name.set("fileloom-rtf-core")
                description.set(project.description)
                url.set("https://github.com/beefiker/fileloom-rtf-core")
                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://opensource.org/licenses/MIT")
                    }
                }
                developers {
                    developer {
                        id.set("jaeyoung")
                        name.set("Jaeyoung")
                    }
                }
                scm {
                    url.set("https://github.com/beefiker/fileloom-rtf-core")
                    connection.set("scm:git:https://github.com/beefiker/fileloom-rtf-core.git")
                    developerConnection.set("scm:git:ssh://git@github.com:beefiker/fileloom-rtf-core.git")
                }
            }
        }
    }
}
