import java.security.MessageDigest
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedDependencyResult

plugins {
    kotlin("jvm")
    alias(libs.plugins.komust)
}

val candidateVersion = providers.gradleProperty("komustCandidateVersion").get()
val candidateGroup = providers.gradleProperty("komustCandidateGroup").get()
val candidatePluginId = providers.gradleProperty("komustCandidatePluginId").get()
val schemaDirectory = providers.gradleProperty("komustSchemaDirectory").map(::file)
val candidateJarHashes = providers.gradleProperty("komustCandidateJarHashes").map(::file)

dependencies {
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val reportVerification = sourceSets.create("reportVerification")

dependencies {
    "reportVerificationImplementation"(platform("org.junit:junit-bom:6.1.3"))
    "reportVerificationImplementation"("org.junit.jupiter:junit-jupiter")
    "reportVerificationImplementation"("com.networknt:json-schema-validator:1.5.6")
    "reportVerificationRuntimeOnly"("org.junit.platform:junit-platform-launcher")
}

kotlin { jvmToolchain(providers.gradleProperty("komustConsumerJava").map(String::toInt).getOrElse(21)) }
tasks.test { useJUnitPlatform() }

val candidateArtifacts = configurations.create("candidateArtifacts") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

val expectedCandidateCoordinates = setOf(
    candidatePluginId to "$candidatePluginId.gradle.plugin",
    candidateGroup to "komust-gradle-plugin",
    candidateGroup to "komust-compiler-plugin",
    candidateGroup to "komust-engine",
    candidateGroup to "komust-scope",
)

dependencies {
    expectedCandidateCoordinates.forEach { (group, artifact) ->
        candidateArtifacts("$group:$artifact:$candidateVersion")
    }
}

tasks.register("verifyCandidateResolution") {
    group = "verification"
    description = "Verifies candidate coordinates, marker linkage, and the automatic compile-only annotation artifact."
    inputs.files(candidateArtifacts, configurations.named("compileClasspath"))
    inputs.file(candidateJarHashes).withPropertyName("candidateJarHashes").optional()
    doLast {
        val resolved = candidateArtifacts.incoming.resolutionResult.allComponents
            .mapNotNull { it.moduleVersion }
            .filter { it.version == candidateVersion }
            .map { it.group to it.name }
            .toSet()
        check(resolved.containsAll(expectedCandidateCoordinates)) {
            "Candidate graph was incomplete: expected $expectedCandidateCoordinates, resolved $resolved"
        }
        val marker = candidateArtifacts.incoming.resolutionResult.allComponents.single {
            it.moduleVersion?.let { module ->
                module.group == candidatePluginId && module.name == "$candidatePluginId.gradle.plugin"
            } == true
        }
        check(marker.dependencies.filterIsInstance<ResolvedDependencyResult>().any {
            it.selected.moduleVersion?.let { module ->
                module.group == candidateGroup && module.name == "komust-gradle-plugin" && module.version == candidateVersion
            } == true
        }) { "Candidate marker did not resolve the same-version Gradle adapter" }

        candidateJarHashes.orNull?.let { file ->
            val expected = file.readLines().associate { line ->
                val (jar, sha256) = line.split(' ', limit = 2)
                jar to sha256
            }
            val actual = candidateArtifacts.incoming.artifacts.artifacts.mapNotNull { artifact ->
                val id = artifact.id.componentIdentifier as? ModuleComponentIdentifier
                if (id?.group != candidateGroup || artifact.file.extension != "jar") return@mapNotNull null
                val bytes = MessageDigest.getInstance("SHA-256").digest(artifact.file.readBytes())
                artifact.file.name to bytes.joinToString("") { "%02x".format(it) }
            }.toMap()
            check(actual == expected) { "Consumer resolved different candidate JARs: expected $expected, resolved $actual" }
        }

        val compilerPlugin = configurations.getByName("compileClasspath").incoming.resolutionResult.allComponents
            .mapNotNull { it.moduleVersion }
            .any {
                it.group == candidateGroup &&
                    it.name == "komust-compiler-plugin" &&
                    it.version == candidateVersion
            }
        check(compilerPlugin) {
            "Applying $candidatePluginId did not supply $candidateGroup:komust-compiler-plugin:$candidateVersion to compileClasspath"
        }
    }
}

tasks.register<Test>("verifyKomustReports") {
    group = "verification"
    description = "Validates the isolated consumer's reports against the public schemas and reconciles their contents."
    dependsOn("mutationTest", "mutationDiscover")
    testClassesDirs = reportVerification.output.classesDirs
    classpath = reportVerification.runtimeClasspath
    useJUnitPlatform()
    systemProperty("komust.candidateVersion", candidateVersion)
    systemProperty("komust.schemaDirectory", schemaDirectory.get().absolutePath)
    systemProperty("komust.reportDirectory", layout.buildDirectory.dir("komust").get().asFile.absolutePath)
}
