plugins {
    kotlin("jvm") version "2.2.10"
    `java-library`
    `maven-publish`
    signing
}

group = providers.gradleProperty("group").orNull ?: "dev.jaeyoung"
version = providers.gradleProperty("version").orNull ?: "0.1.0"

description = "Fileloom Rich Text Format parsing core"

val centralPublishingDir = layout.buildDirectory.dir("central-publishing")
val mavenCentralBundleDir = layout.buildDirectory.dir("maven-central-bundle")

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

val requiresSigning = !version.toString().endsWith("SNAPSHOT") &&
    gradle.startParameter.taskNames.any { it.contains("publish", ignoreCase = true) }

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

    repositories {
        maven {
            name = "centralPublishing"
            url = centralPublishingDir.get().asFile.toURI()
        }
    }
}

signing {
    isRequired = requiresSigning
    if (requiresSigning) {
        useGpgCmd()
    }
    sign(publishing.publications["mavenJava"])
}

tasks.withType<org.gradle.plugins.signing.Sign>().configureEach {
    onlyIf { requiresSigning }
}

val cleanMavenCentralBundle by tasks.registering(Delete::class) {
    delete(centralPublishingDir, mavenCentralBundleDir)
}

tasks.named("publishMavenJavaPublicationToCentralPublishingRepository") {
    dependsOn(cleanMavenCentralBundle)
}

tasks.register<Zip>("publishToMavenCentralBundle") {
    description = "Builds a Maven Central upload bundle ZIP under build/maven-central-bundle/."
    group = "publishing"
    dependsOn("publishMavenJavaPublicationToCentralPublishingRepository")
    from(centralPublishingDir)
    destinationDirectory.set(mavenCentralBundleDir)
    archiveFileName.set("${project.name}-${project.version}-maven-central-bundle.zip")
    doLast {
        logger.lifecycle("Maven Central bundle ready at ${archiveFile.get().asFile.absolutePath}")
        logger.lifecycle("Upload at https://central.sonatype.com/publishing")
    }
}
