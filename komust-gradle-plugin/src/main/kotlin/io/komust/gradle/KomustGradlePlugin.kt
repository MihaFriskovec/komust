package io.komust.gradle

import io.komust.scope.ScopeResolutionException
import io.komust.scope.ScopeResolver
import org.gradle.api.Project
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.Usage
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Provider
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.TaskProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilerPluginSupportPlugin
import org.jetbrains.kotlin.gradle.plugin.SubpluginArtifact
import org.jetbrains.kotlin.gradle.plugin.SubpluginOption
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.util.Properties

/**
 * The thin Gradle adapter over `komust-engine` (ADR-0005).
 *
 * Responsibilities, and nothing else:
 *
 *  - a **dedicated mutation compilation** of the production sources, applied via
 *    the official [KotlinCompilerPluginSupportPlugin] — its `applyToCompilation`
 *    returns the `SubpluginOption`s (the `scope.json` path, operator policy, the
 *    manifest path). The ordinary `compileKotlin` is never touched;
 *  - the property-based [KomustExtension] (`komust {}`) DSL;
 *  - [KomustResolveScopeTask] — git diff → `scope.json`, before the mutation
 *    compile;
 *  - the single [MutationTestTask] (`mutationTest`), **not** wired into `check`,
 *    which forks the engine with the [engine input contract][EngineInputWriter].
 *
 * All mutation / coverage / execution logic lives in the engine.
 */
public class KomustGradlePlugin : KotlinCompilerPluginSupportPlugin {

    private lateinit var extension: KomustExtension

    /** The plugin's own public coordinates, generated from the single build authority. */
    private val pluginCoordinates: Properties by lazy {
        KomustGradlePlugin::class.java.classLoader
            .getResourceAsStream("io/komust/gradle/komust-version.properties")
            ?.use { Properties().apply { load(it) } }
            ?: Properties().apply {
                setProperty("version", "0.1.0-SNAPSHOT")
                setProperty("group", "io.komust")
            }
    }
    private val pluginVersion: String by lazy { pluginCoordinates.getProperty("version") }
    private val pluginGroup: String by lazy { pluginCoordinates.getProperty("group") }
    private lateinit var resolveScope: TaskProvider<KomustResolveScopeTask>
    private lateinit var mutationTest: TaskProvider<MutationTestTask>

    override fun apply(target: Project) {
        extension = target.extensions.create(KomustExtension.NAME, KomustExtension::class.java).apply {
            // No baseRef convention: unset ⇒ the scope resolver auto-detects the
            // default branch (origin/HEAD → origin/main → main → master). Setting
            // it pins the diff base explicitly, like a persistent `--since`.
            workers.convention(Runtime.getRuntime().availableProcessors())
            timeoutFactor.convention(3.0)
            cache.convention(true)
            sourceSets.convention(listOf(SourceSet.MAIN_SOURCE_SET_NAME))
            operators.experimental.convention(false)
            output.humanReport.convention(true)
            output.consoleSurvivorsOnly.convention(false)
        }

        val komustVersion = pluginVersion
        val komustDir = target.layout.buildDirectory.dir("komust")

        val engineDeps = target.configurations.dependencyScope("komustEngine") {
            it.description = "The komust-engine the mutationTest task forks."
        }
        val engineClasspath = target.configurations.resolvable("komustEngineClasspath") {
            it.extendsFrom(engineDeps.get())
            it.attributes { attrs ->
                attrs.attribute(Usage.USAGE_ATTRIBUTE, target.objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
                attrs.attribute(Category.CATEGORY_ATTRIBUTE, target.objects.named(Category::class.java, Category.LIBRARY))
            }
        }
        // Not "komustRuntime[Classpath]": the mutation KotlinCompilation is named
        // "komust" (MUTATION_COMPILATION_NAME), so the Kotlin plugin already owns
        // the `komust*` compilation-derived configuration names (komustRuntimeClasspath, …).
        val runtimeGuardDeps = target.configurations.dependencyScope("komustRuntimeGuard") {
            it.description = "io.komust.runtime — the woven guard, on every forked classpath."
        }
        val runtimeGuardClasspath = target.configurations.resolvable("komustRuntimeGuardClasspath") {
            it.extendsFrom(runtimeGuardDeps.get())
            it.attributes { attrs ->
                attrs.attribute(Usage.USAGE_ATTRIBUTE, target.objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
                attrs.attribute(Category.CATEGORY_ATTRIBUTE, target.objects.named(Category::class.java, Category.LIBRARY))
            }
        }
        target.dependencies.add(engineDeps.name, "$pluginGroup:komust-engine:$komustVersion")
        target.dependencies.add(runtimeGuardDeps.name, "$pluginGroup:komust-compiler-plugin:$komustVersion")

        resolveScope = target.tasks.register(KomustResolveScopeTask.NAME, KomustResolveScopeTask::class.java) { task ->
            task.group = GROUP
            task.description = "Resolves the komust Mutation Scope (git diff) and writes scope.json."
            task.projectDirectory.set(target.layout.projectDirectory)
            task.baseRef.set(extension.baseRef)
            task.scopeJson.set(komustDir.map { it.file("scope.json") })
            task.scopeMode.set(komustDir.map { it.file("scope.mode") })
        }

        mutationTest = target.tasks.register(MutationTestTask.NAME, MutationTestTask::class.java) { task ->
            task.group = GROUP
            task.description = "Runs komust mutation testing over the git-modified production sources."
            task.outputDirectory.set(komustDir)
            task.engineClasspath.from(target.provider { if (task.verified.get()) target.files() else engineClasspath.get() })
            task.runtimeGuardClasspath.from(target.provider { if (task.verified.get()) target.files() else runtimeGuardClasspath.get() })
            task.workers.set(extension.workers)
            task.timeoutFactor.set(extension.timeoutFactor)
            task.cache.set(extension.cache)
            task.humanReport.set(extension.output.humanReport)
            task.consoleSurvivorsOnly.set(extension.output.consoleSurvivorsOnly)
            task.komustVersion.set(komustVersion)
            task.kotlinVersion.set(runCatching { target.getKotlinPluginVersion() }.getOrDefault("unknown"))
            task.verifiedTestTasks.set(extension.verifiedTestTasks)
            task.verified.convention(extension.verifiedTestTasks.map { it.isNotEmpty() })
            task.dependsOn(target.provider { if (task.verified.get()) emptyList() else listOf(resolveScope) })
            task.outputs.upToDateWhen { !task.verified.get() }
        }
        val upToDateNotice = target.tasks.register("komustMutationTestUpToDateNotice") { task ->
            task.description = "Shows where the existing komust reports are when mutationTest is up-to-date."
            task.notCompatibleWithConfigurationCache("Reads the mutationTest task's execution state")
            task.onlyIf("mutationTest was up-to-date") { mutationTest.get().state.upToDate }
            task.doLast {
                task.logger.lifecycle(
                    "komust: mutationTest is up-to-date — reports → ${komustDir.get().asFile}",
                )
            }
        }
        mutationTest.configure { it.finalizedBy(upToDateNotice) }

        // A single set of `@Option`s on `mutationTest` drives scope resolution
        // too — feed its values across as plain value providers (no task dep).
        resolveScope.configure { scope ->
            scope.allScope.set(mutationTest.flatMap { it.allScope })
            scope.since.set(mutationTest.flatMap { it.since })
            scope.files.set(mutationTest.flatMap { it.files })
            scope.scopeDocument.set(mutationTest.flatMap { it.scopeDocument })
        }

        target.plugins.withId("org.jetbrains.kotlin.jvm") {
            // `SuppressMutations` is part of the public consumer surface. Make
            // the exact compiler-plugin artifact that owns the annotation
            // visible to ordinary production compilation without leaking it
            // onto the consumer's runtime classpath.
            target.dependencies.add(
                "compileOnly",
                "$pluginGroup:komust-compiler-plugin:$komustVersion",
            )
            wireMutationCompilation(target)
            wireAuthoredDiscovery(target)
            mutationTest.configure { task ->
                task.verifiedOwner.set(target.path)
                task.verifiedCatalog.set(target.layout.buildDirectory.file("komust/authored-edits-main.json"))
                task.verifiedRoot.set(target.rootProject.layout.projectDirectory)
                task.verifiedBuildOutputs.set(target.provider {
                    target.rootProject.allprojects.map { it.layout.buildDirectory.get().asFile.absolutePath }
                })
                task.verifiedRebuildTasks.set(target.provider { downstreamReplayCompilations(target) })
                task.verifiedStandalone.set(target.provider { target.gradle.includedBuilds.isEmpty() })
                task.verifiedOffline.set(target.gradle.startParameter.isOffline)
                task.verifiedMaxWorkers.set(target.gradle.startParameter.maxWorkerCount)
                task.verifiedProjectProperties.set(target.gradle.startParameter.projectProperties)
                task.verifiedSystemProperties.set(target.gradle.startParameter.systemPropertiesArgs)
            }
            target.tasks.register("mutationReplay", LiteralReplayTask::class.java) { task ->
                task.group = GROUP
                task.description = "Replays one authored Kotlin source edit with the consumer's Gradle Test tasks."
                task.ownerModule.set(target.path)
                task.replayKotlinVersion.set(runCatching { target.getKotlinPluginVersion() }.getOrDefault("unknown"))
                task.replayMaxWorkers.set(target.gradle.startParameter.maxWorkerCount)
                task.replayProjectProperties.set(target.gradle.startParameter.projectProperties)
                task.replaySystemProperties.set(target.gradle.startParameter.systemPropertiesArgs)
                task.enabledOperators.set(extension.operators.enabled)
                task.disabledOperators.set(extension.operators.disabled)
                task.experimentalOperators.set(extension.operators.experimental)
                task.rebuildTasks.set(target.provider { downstreamReplayCompilations(target) })
                task.authoredCatalog.set(target.layout.buildDirectory.file("komust/authored-edits-main.json"))
                task.rootDirectory.set(target.rootProject.layout.projectDirectory)
                task.buildOutput.set(target.rootProject.layout.buildDirectory)
                task.buildOutputs.set(target.provider {
                    target.rootProject.allprojects.map { it.layout.buildDirectory.get().asFile.absolutePath }
                })
                task.standalone.set(target.provider { target.gradle.includedBuilds.isEmpty() })
                task.offline.set(target.gradle.startParameter.isOffline)
            }
        }
    }

    // --- The dedicated mutation compilation -------------------------------

    private fun wireMutationCompilation(project: Project) {
        val kotlin = project.extensions.getByType(KotlinJvmProjectExtension::class.java)
        val kotlinTarget = kotlin.target
        val mainCompilation = kotlinTarget.compilations.getByName(SourceSet.MAIN_SOURCE_SET_NAME)
        val classesDir = project.layout.buildDirectory.dir("komust/classes/main")
        val manifestFile = project.layout.buildDirectory.file("komust/mutants-main.json")

        project.afterEvaluate {
            val configured = extension.sourceSets.getOrElse(listOf(SourceSet.MAIN_SOURCE_SET_NAME))
            if (configured != listOf(SourceSet.MAIN_SOURCE_SET_NAME)) {
                project.logger.warn(
                    "komust: `komust { sourceSets = $configured }` is reserved — v1 mutates only `main`.",
                )
            }
        }

        val mutation = kotlinTarget.compilations.create(MUTATION_COMPILATION_NAME)
        mutation.defaultSourceSet.kotlin.setSrcDirs(mainCompilation.defaultSourceSet.kotlin.srcDirs)

        mutation.compileTaskProvider.configure { compileTask ->
            (compileTask as KotlinCompile).apply {
                // Same dependencies the ordinary main compile sees, plus the
                // `io.komust.runtime` guard so `mutantActive(...)` resolves.
                libraries.from(mainCompilation.compileDependencyFiles)
                libraries.from(project.configurations.getByName("komustRuntimeGuardClasspath"))
                destinationDirectory.set(classesDir)
                if (replaysIrIn(project)) {
                    source(mainCompilation.defaultSourceSet.kotlin)
                    source(mainCompilation.compileTaskProvider.map { (it as KotlinCompile).javaSources })
                    useCompilerOptionsFrom(mainCompilation, preserveModuleName = true)
                    incremental = false
                } else {
                    dependsOn(resolveScope)
                }
            }
        }

        mutationTest.configure { task ->
            task.classesUnderTest.from(classesDir)
            task.mutationManifests.from(manifestFile)
            task.dependsOn(project.provider {
                if (task.verified.get()) emptyList() else listOf(mutation.compileTaskProvider)
            })
        }

        kotlinTarget.compilations.findByName(SourceSet.TEST_SOURCE_SET_NAME)?.let { testCompilation ->
            mutationTest.configure { task ->
                task.testClassRoots.from(project.provider {
                    if (task.verified.get()) project.files() else testCompilation.output.classesDirs
                })
                task.testRuntimeClasspath.from(project.provider {
                    if (task.verified.get()) project.files() else testCompilation.runtimeDependencyFiles
                })
                task.mainRuntimeClasspath.from(project.provider {
                    if (task.verified.get()) project.files() else mainCompilation.runtimeDependencyFiles
                })
                task.dependsOn(project.provider {
                    if (task.verified.get()) emptyList() else listOf(testCompilation.compileTaskProvider)
                })
            }
        }
    }

    private fun wireAuthoredDiscovery(project: Project) {
        val kotlin = project.extensions.getByType(KotlinJvmProjectExtension::class.java)
        val main = kotlin.target.compilations.getByName(SourceSet.MAIN_SOURCE_SET_NAME)
        val discovery = kotlin.target.compilations.create(DISCOVERY_COMPILATION_NAME)
        val catalog = project.layout.buildDirectory.file("komust/authored-edits-main.json")
        val discoveryScope = project.tasks.register("komustResolveDiscoveryScope", KomustResolveScopeTask::class.java)
        val discover = project.tasks.register("mutationDiscover", MutationDiscoverTask::class.java) { task ->
            task.group = GROUP
            task.description = "Discovers authored Kotlin edits in the requested Mutation Scope."
            task.catalog.set(catalog)
            task.dependsOn(discovery.compileTaskProvider)
            task.sources.from(main.defaultSourceSet.kotlin)
        }
        val verifiedReport = project.layout.buildDirectory.file("komust/verified-report.json")
        project.gradle.taskGraph.whenReady { graph ->
            val taskPath = project.path.trimEnd(':') + ":" + MutationTestTask.NAME
            if (!project.gradle.startParameter.isDryRun && graph.hasTask(taskPath) && mutationTest.get().verified.get()) {
                initializeVerifiedCampaignReport(verifiedReport.get().asFile.toPath())
            }
        }
        mutationTest.configure { task ->
            task.dependsOn(project.provider {
                if (task.verified.get()) listOf(discover) else emptyList()
            })
        }
        discover.configure { discoverTask ->
            discoverTask.allScope.convention(mutationTest.flatMap { it.allScope })
            discoverTask.since.convention(mutationTest.flatMap { it.since })
            discoverTask.files.convention(mutationTest.flatMap { it.files })
            discoverTask.scopeDocument.convention(mutationTest.flatMap { it.scopeDocument })
        }
        discoveryScope.configure { scope ->
            scope.projectDirectory.set(project.rootProject.layout.projectDirectory)
            scope.baseRef.set(extension.baseRef)
            // These are discovery inputs. Keep them outside mutationTest's output directory.
            scope.scopeJson.set(project.layout.buildDirectory.file("$DISCOVERY_SCOPE_PATH.json"))
            scope.scopeMode.set(project.layout.buildDirectory.file("$DISCOVERY_SCOPE_PATH.mode"))
            scope.allScope.set(discover.flatMap { it.allScope })
            scope.since.set(discover.flatMap { it.since })
            scope.files.set(discover.flatMap { it.files })
            scope.scopeDocument.set(discover.flatMap { it.scopeDocument })
            scope.outputs.upToDateWhen { false }
        }
        discovery.compileTaskProvider.configure { compile ->
            (compile as KotlinCompile).apply {
                source(main.defaultSourceSet.kotlin)
                source(main.compileTaskProvider.map { (it as KotlinCompile).javaSources })
                libraries.from(main.compileDependencyFiles)
                destinationDirectory.set(project.layout.buildDirectory.dir("komust/discovery-classes"))
                dependsOn(discoveryScope)
                inputs.file(discoveryScope.flatMap { it.scopeJson })
                inputs.file(discoveryScope.flatMap { it.scopeMode })
                outputs.file(catalog)
                // Discovery needs the full set even if Kotlin could selectively
                // recompile changed sources and leave other classes untouched.
                incremental = false

                useCompilerOptionsFrom(main)
            }
        }
    }

    private fun KotlinCompile.useCompilerOptionsFrom(main: KotlinCompilation<*>, preserveModuleName: Boolean = false) {
        val mainOptions = main.compileTaskProvider.map { (it as KotlinCompile).compilerOptions }
        compilerOptions.apply {
            apiVersion.set(mainOptions.flatMap { it.apiVersion })
            languageVersion.set(mainOptions.flatMap { it.languageVersion })
            jvmTarget.set(mainOptions.flatMap { it.jvmTarget })
            jvmDefault.set(mainOptions.flatMap { it.jvmDefault })
            optIn.set(mainOptions.flatMap { it.optIn })
            freeCompilerArgs.set(mainOptions.flatMap { it.freeCompilerArgs })
            progressiveMode.set(mainOptions.flatMap { it.progressiveMode })
            javaParameters.set(mainOptions.flatMap { it.javaParameters })
            noJdk.set(mainOptions.flatMap { it.noJdk })
            if (preserveModuleName) moduleName.set(mainOptions.flatMap { it.moduleName })
        }
    }

    // --- KotlinCompilerPluginSupportPlugin -------------------------------

    override fun getCompilerPluginId(): String = COMPILER_PLUGIN_ID

    override fun getPluginArtifact(): SubpluginArtifact =
        SubpluginArtifact(pluginGroup, "komust-compiler-plugin", pluginVersion)

    override fun isApplicable(kotlinCompilation: KotlinCompilation<*>): Boolean =
        kotlinCompilation.name in setOf(MUTATION_COMPILATION_NAME, DISCOVERY_COMPILATION_NAME)

    override fun applyToCompilation(kotlinCompilation: KotlinCompilation<*>): Provider<List<SubpluginOption>> {
        val project = kotlinCompilation.project
        val discovery = kotlinCompilation.name == DISCOVERY_COMPILATION_NAME
        if (kotlinCompilation.name == MUTATION_COMPILATION_NAME && replaysIrIn(project)) {
            return project.provider {
                buildList {
                    add(SubpluginOption("manifest", System.getProperty("komust.replay.irManifest")))
                    add(SubpluginOption("projectDir", project.rootDir.absolutePath))
                    // Kotlin's build-tools API splits the serialized options at commas.
                    listOf("arithmetic", "relational", "equality", "boolean-logic", "boolean-inversion",
                        "constant-boundary", "boolean-return", "nullable-return", "increment", "empty-return", "void-call")
                        .forEach { add(SubpluginOption("disabledOperators", it)) }
                    add(SubpluginOption("enabledOperators", System.getProperty("komust.replay.irOperator")))
                }
            }
        }
        val scopeBase = if (discovery) DISCOVERY_SCOPE_PATH else "komust/scope"
        val scopeJson = project.layout.buildDirectory.file("$scopeBase.json")
        val scopeMode = project.layout.buildDirectory.file("$scopeBase.mode")
        val repositoryRoot = project.providers.of(DiscoveryRepositoryRoot::class.java) {
            it.parameters.root.set(project.rootProject.layout.projectDirectory)
        }

        return project.provider {
            buildList {
                if (discovery) {
                    val catalog = project.layout.buildDirectory.file("komust/authored-edits-main.json").get().asFile
                    add(SubpluginOption("authoredCatalog", catalog.absolutePath))
                    add(SubpluginOption("authoredModule", project.path))
                    add(SubpluginOption("authoredSourceSet", SourceSet.MAIN_SOURCE_SET_NAME))
                    add(SubpluginOption("projectDir", repositoryRoot.get()))
                } else {
                    val manifest = project.layout.buildDirectory.file("komust/mutants-main.json").get().asFile
                    add(SubpluginOption("manifest", manifest.absolutePath))
                    add(SubpluginOption("projectDir", project.projectDir.absolutePath))
                }

                extension.operators.disabled.get().forEach { add(SubpluginOption("disabledOperators", it)) }
                extension.operators.enabled.get().forEach { add(SubpluginOption("enabledOperators", it)) }
                if (extension.operators.experimental.getOrElse(false)) {
                    add(SubpluginOption("experimentalTier", "true"))
                }

                // scope.mode == "all" (the `--all` run) ⇒ omit the option so the
                // compiler weaves the whole module (MutationScopeFilter.unfiltered).
                val mode = scopeMode.get().asFile.takeIf { it.isFile }?.readText()?.trim()
                val json = scopeJson.get().asFile
                if (mode != "all" && json.isFile) {
                    add(SubpluginOption("scope", json.absolutePath))
                }
            }
        }
    }

    private fun replaysIrIn(project: Project): Boolean =
        System.getProperty("komust.replay.irOwner") == project.path

    internal companion object {
        const val GROUP: String = "verification"
        const val COMPILER_PLUGIN_ID: String = "io.komust.compiler"

        /** The one dedicated mutation compilation — distinct from `main`, so `compileKotlin` stays mutant-free. */
        const val MUTATION_COMPILATION_NAME: String = "komust"
        const val DISCOVERY_COMPILATION_NAME: String = "komustDiscovery"
        private const val DISCOVERY_SCOPE_PATH = "komust-discovery/scope"
    }
}

internal abstract class DiscoveryRepositoryRoot : ValueSource<String, DiscoveryRepositoryRoot.Parameters> {
    interface Parameters : ValueSourceParameters {
        val root: DirectoryProperty
    }

    override fun obtain(): String {
        val root = parameters.root.get().asFile.toPath()
        return try {
            ScopeResolver().repositoryRoot(root).toString()
        } catch (_: ScopeResolutionException) {
            root.toString() // --all also works outside a Git checkout.
        }
    }
}
