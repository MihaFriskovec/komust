import com.gradle.publish.PublishTask
import io.komust.conventions.PublicIdentity
import java.nio.file.Files
import org.gradle.plugin.compatibility.compatibility
import org.gradle.plugin.devel.tasks.ValidatePlugins

plugins {
    id("komust.kotlin-module")
    id("com.gradle.plugin-publish")
}

val publicPluginId = PublicIdentity.named(
    providers.gradleProperty("komustPublicIdentity").getOrElse("preferred"),
).pluginId

// Keep the test listener isolated from the Gradle plugin's own classloader.
val replayListener = sourceSets.create("replayListener")
val replayListenerJar = tasks.register<Jar>("replayListenerJar") {
    archiveFileName.set("replay-listener.jar")
    destinationDirectory.set(layout.buildDirectory.dir("replay-listener"))
    from(replayListener.output)
}
tasks.named<JavaCompile>(replayListener.compileJavaTaskName) {
    options.release.set(17)
}
tasks.processResources {
    from(replayListenerJar)
}

dependencies {
    // The thin adapter invokes the scope resolver in-process (ADR-0005 §1) to
    // produce scope.json before the mutation compilation runs.
    implementation(project(":komust-scope"))

    // The Kotlin Gradle plugin — `KotlinCompilerPluginSupportPlugin`,
    // `SubpluginOption`, `KotlinCompilation`, `KotlinCompile`. Provided by the
    // consumer build's own Kotlin plugin at apply time; never bundled
    // (ADR-0005 §3), so `compileOnly`.
    compileOnly(libs.kotlin.gradle.plugin)

    implementation(libs.kotlinx.serialization.json)
    add(replayListener.compileOnlyConfigurationName, platform(libs.junit.bom))
    add(replayListener.compileOnlyConfigurationName, libs.junit.platform.launcher)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(gradleTestKit())
    // The wiring unit tests reference KGP types (SubpluginArtifact, …) directly.
    testImplementation(libs.kotlin.gradle.plugin)
}

// The compiler-plugin artifact coordinates (`getPluginArtifact`) and the engine
// coordinates the fork resolves both track the plugin's own version — exposed to
// the code through a generated properties resource.
val komustVersionResource: Provider<Directory> = layout.buildDirectory.dir("generated/komust-version")
val generateKomustVersion = tasks.register("generateKomustVersion") {
    val outDir = komustVersionResource
    val version = project.version.toString()
    val group = project.group.toString()
    inputs.property("version", version)
    inputs.property("group", group)
    outputs.dir(outDir)
    doLast {
        outDir.get().file("io/komust/gradle/komust-version.properties").asFile.apply {
            parentFile.mkdirs()
            writeText("version=$version\ngroup=$group\n")
        }
    }
}
sourceSets.main {
    resources.srcDir(generateKomustVersion)
}

gradlePlugin {
    website.set("https://github.com/MihaFriskovec/komust")
    vcsUrl.set("https://github.com/MihaFriskovec/komust")
    plugins {
        create("komust") {
            id = publicPluginId
            implementationClass = "io.komust.gradle.KomustGradlePlugin"
            displayName = "komust"
            description = "Kotlin-native mutation testing — the mutationTest task and komust {} DSL."
            tags.set(listOf("kotlin", "mutation-testing", "testing", "test-quality"))
            compatibility {
                features {
                    configurationCache = false
                }
            }
        }
    }
}

tasks.withType<ValidatePlugins>().configureEach {
    enableStricterValidation.set(true)
    failOnWarning.set(true)
}

val qualifiedPortalFiles = providers.gradleProperty("komustQualifiedPortalFiles")
tasks.named<PublishTask>("publishPlugins") {
    dependsOn("validatePlugins", "validateReleaseAuthority")
    doFirst {
        val directory = qualifiedPortalFiles.orNull
        if (directory == null && validateOnly.getOrElse(false)) return@doFirst
        val qualified = directory?.let(::file)
            ?: throw GradleException("Use the release command to publish qualified Plugin Portal files")
        val publication = normalizedMavenPublication.get()
        val prefix = "${publication.artifactId}-${publication.version}"
        val artifacts = publication.allArtifacts.associateBy {
            val classifier = it.classifier?.let { classifier -> "-$classifier" }.orEmpty()
            "$prefix$classifier.${it.extension}"
        }
        val expected = qualified.list()?.toSet()
        if (expected != artifacts.keys || artifacts.size != publication.allArtifacts.size) {
            throw GradleException("Plugin Portal publication has a different file set from qualification")
        }
        artifacts.forEach { (name, artifact) ->
            if (Files.mismatch(qualified.resolve(name).toPath(), artifact.file.toPath()) != -1L) {
                throw GradleException("Plugin Portal artifact differs from qualification: $name")
            }
        }
    }
}

// The functional (TestKit) smoke test publishes the four komust modules to a
// local file repository the fixture build resolves the compiler plugin + engine
// from; wire the dependency and hand the test the coordinates.
val testMavenRepo: Provider<Directory> = rootProject.layout.buildDirectory.dir("test-maven")
val publishTasks = listOf(
    ":komust-compiler-plugin", ":komust-scope", ":komust-engine", ":komust-gradle-plugin",
).map { "$it:publishAllPublicationsToTestMavenRepository" }

tasks.named<Test>("test") {
    dependsOn(publishTasks)
    // maven-metadata.xml always points at the freshest SNAPSHOT; the smoke test
    // passes --refresh-dependencies so a stale one is never resolved.
    systemProperty("komust.testMavenRepo", testMavenRepo.get().asFile.absolutePath)
    systemProperty("komust.version", project.version.toString())
    systemProperty("komust.group", project.group.toString())
    systemProperty("komust.pluginId", publicPluginId)
    systemProperty("komust.kotlinVersion", libs.versions.kotlin.get())
    // TestKit forks a Gradle build that itself forks compiler + engine JVMs — give it room.
    maxHeapSize = "1g"
}
