import org.gradle.api.file.DuplicatesStrategy

val kotlin_version: String by project
val logback_version: String by project

plugins {
    kotlin("jvm") version "2.2.20"
    kotlin("plugin.serialization") version "2.2.20"
    id("io.ktor.plugin") version "3.3.0"
    id("org.graalvm.buildtools.native") version "0.10.3"
}

group = "io.smileinspector"

val appVersion: String = listOf(
    findProperty("appVersion") as String?,
    System.getenv("APP_VERSION"),
).firstNotNullOfOrNull { it?.trim()?.removePrefix("v")?.takeIf(String::isNotEmpty) } ?: "0.0.0-local"

version = appVersion

repositories {
    mavenCentral()
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass = "io.smileinspector.cacheservice.ApplicationKt"
}

tasks.withType<Jar>().configureEach {
    manifest {
        attributes(
            "Implementation-Title" to project.name,
            "Implementation-Version" to project.version.toString(),
        )
    }
}

// Compiled in rather than read from the jar manifest: the manifest is absent when running
// from class dirs (./gradlew run, tests) and its survival into the native image is not guaranteed.
val generateBuildInfo by tasks.registering {
    val buildInfoDir = layout.buildDirectory.dir("generated/buildInfo")
    inputs.property("appVersion", appVersion)
    outputs.dir(buildInfoDir)
    doLast {
        val target = buildInfoDir.get().file("io/smileinspector/cacheservice/BuildInfo.kt").asFile
        target.parentFile.mkdirs()
        target.writeText(
            """
            package io.smileinspector.cacheservice

            object BuildInfo {
                const val VERSION: String = "$appVersion"
            }
            """.trimIndent() + "\n"
        )
    }
}

kotlin.sourceSets.named("main") {
    this.kotlin.srcDir(generateBuildInfo)
}

dependencies {
    implementation("io.ktor:ktor-server-core-jvm")
    implementation("io.ktor:ktor-server-cio")
    implementation("io.ktor:ktor-server-content-negotiation")
    implementation("io.ktor:ktor-serialization-kotlinx-json")
    implementation("io.ktor:ktor-server-request-validation")

    implementation("io.ktor:ktor-server-config-yaml")
    implementation("io.ktor:ktor-server-call-logging")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-slf4j:1.10.2")

    // Ktor client
    implementation("io.ktor:ktor-client-core")
    implementation("io.ktor:ktor-client-cio")
    implementation("io.ktor:ktor-client-content-negotiation")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.6.1")
    implementation("com.cronutils:cron-utils:9.2.1")
    implementation("ch.qos.logback:logback-classic:$logback_version")

    // Exposed + SQLite
    implementation("org.jetbrains.exposed:exposed-core:0.56.0")
    implementation("org.jetbrains.exposed:exposed-dao:0.56.0")
    implementation("org.jetbrains.exposed:exposed-jdbc:0.56.0")
    implementation("org.jetbrains.exposed:exposed-java-time:0.56.0")
    implementation("org.xerial:sqlite-jdbc:3.46.1.0")

    testImplementation("io.ktor:ktor-server-test-host")
    testImplementation("io.ktor:ktor-client-mock")
    testImplementation("io.mockk:mockk:1.13.13")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:$kotlin_version")
}

val env = (findProperty("env") as String?) ?: "dev"
val configDir = (findProperty("configDir") as String?)?.takeIf(String::isNotBlank) ?: "src/main/resources"
val apiBaseUrl = (findProperty("apiBaseUrl") as String?)?.takeIf(String::isNotBlank)

tasks.processResources {
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    inputs.property("apiBaseUrl", apiBaseUrl ?: "")

    from("src/main/resources") {
        exclude("application-*.yaml")
        exclude("application-*.conf")
    }

    from(configDir) {
        include("application-$env.yaml")
        rename("application-$env.yaml", "application.yaml")
        if (apiBaseUrl != null) {
            filter { it.replace(Regex("^(\\s*apiBaseUrl:).*"), "\$1 \"$apiBaseUrl\"") }
        }
    }
}

// ---------- GraalVM Native Image ----------
graalvmNative {
    toolchainDetection.set(true)

    binaries {
        all {
            imageName.set("local-cache-service")

            buildArgs.addAll(listOf(
                "--no-fallback",
                "--enable-http",
                "--enable-https",
                "--install-exit-handlers",
                "-H:+ReportExceptionStackTraces",
                "--initialize-at-run-time=io.ktor.network.selector.InterestSuspensionsMap",
                "--initialize-at-build-time=kotlin.DeprecationLevel"

                // "--initialize-at-run-time=kotlin.*"
            ))

            // Windows-only: register SunMSCAPI for runtime Windows-ROOT access.
            // The provider class exists only on a Windows JDK, so guard by build host OS.
            if (org.gradle.internal.os.OperatingSystem.current().isWindows) {
                buildArgs.add("-H:AdditionalSecurityProviders=sun.security.mscapi.SunMSCAPI")
            }

            resources {
                autodetect()
                includedPatterns.add("application.yaml")
                includedPatterns.add("application.yml")
                includedPatterns.add("application.conf")
                includedPatterns.add("logback.xml")
                includedPatterns.add("META-INF/native-image/reflect-config.json")
                includedPatterns.add("static/.*")
            }
        }
    }
}

tasks.named("nativeCompile") {
    dependsOn(tasks.processResources)
}
