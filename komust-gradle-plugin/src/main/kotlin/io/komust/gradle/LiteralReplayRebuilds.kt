package io.komust.gradle

import org.gradle.api.Project
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.tasks.SourceSet
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import java.nio.file.Files
import java.nio.file.Path

internal fun downstreamReplayCompilations(owner: Project): List<String> {
    val projects = owner.rootProject.allprojects
    if (projects.size == 1) return emptyList()

    val mainCompilations = projects.associateWith { project ->
        project.extensions.findByType(KotlinJvmProjectExtension::class.java)
            ?.target?.compilations?.findByName(SourceSet.MAIN_SOURCE_SET_NAME)
    }
    val dependencies = projects.associate { project ->
        val compileClasspath = mainCompilations[project]?.compileDependencyConfigurationName ?: "compileClasspath"
        val upstream = project.configurations.findByName(compileClasspath)
            ?.allDependencies?.withType(ProjectDependency::class.java).orEmpty()
        project.path to upstream.mapTo(mutableSetOf()) { it.path }
    }

    // A dependency can inline the owning module and then expose its own inline declarations.
    val required = mutableSetOf(owner.path)
    do {
        val more = dependencies.filter { (module, upstream) ->
            module !in required && upstream.any(required::contains)
        }.keys
    } while (required.addAll(more))

    return mainCompilations.mapNotNull { (project, compilation) ->
        if (project.path in required && compilation != null) {
            project.path.trimEnd(':') + ":" + compilation.compileTaskProvider.name
        } else {
            null
        }
    }
}

internal data class ReplayRebuild(val taskPath: String, val status: String, val reason: String?) {
    val module: String get() = taskPath.substringBeforeLast(':').ifEmpty { ":" }
    val completed: Boolean get() = status == "REBUILT" || status == "NO_SOURCES"
}

internal fun readReplayRebuilds(capture: Path, tasks: List<String>): List<ReplayRebuild> =
    tasks.mapIndexed { index, taskPath ->
        val file = capture.resolve("rebuild-$index.txt")
        if (Files.isRegularFile(file)) {
            val record = Files.readString(file)
            ReplayRebuild(taskPath, record.substringBefore('\n'), record.substringAfter('\n', "").ifBlank { null })
        } else {
            ReplayRebuild(taskPath, "NOT_RUN", "The required compilation did not execute.")
        }
    }
