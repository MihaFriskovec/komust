import java.util.Properties

pluginManagement {
    includeBuild("../")
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

rootProject.name = "komust-example"

// Substitute the engine and compiler artifacts from the same source build.
includeBuild("../")

val komustProperties = Properties().apply {
    file("../gradle.properties").reader().use { load(it) }
}
val komustPluginId = when (val identity = komustProperties.getProperty("komustPublicIdentity")) {
    "preferred" -> "io.komust"
    "github-fallback" -> "io.github.mihafriskovec.komust"
    else -> error("Unknown komustPublicIdentity '$identity'")
}

dependencyResolutionManagement {
    versionCatalogs {
        create("libs") {
            plugin("komust", komustPluginId).version(komustProperties.getProperty("komustVersion"))
        }
    }
    repositories {
        mavenCentral()
    }
}
