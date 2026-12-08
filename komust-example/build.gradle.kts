plugins {
    // Pinned to the same Kotlin the komust compiler plugin is built against
    // (gradle/libs.versions.toml) — the K2 compiler-plugin ABI is version-specific.
    kotlin("jvm") version "2.4.0"

    alias(libs.plugins.komust)
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(21)
}

tasks.test {
    useJUnitPlatform()
}
