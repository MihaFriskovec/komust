package io.komust.gradle

import io.komust.scope.AuthoredCatalog
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.options.Option
import org.gradle.work.DisableCachingByDefault

@DisableCachingByDefault(because = "Reports the catalog produced by the dedicated discovery compilation")
public abstract class MutationDiscoverTask : DefaultTask() {
    @get:Internal
    @get:Option(option = "all", description = "Discover authored edits in the whole module.")
    public abstract val allScope: Property<Boolean>

    @get:Internal
    @get:Option(option = "since", description = "Use a different git base ref for the Mutation Scope.")
    public abstract val since: Property<String>

    @get:Internal
    @get:Option(option = "files", description = "Discover only in these comma-separated file globs.")
    public abstract val files: Property<String>

    @get:Internal
    @get:Option(option = "scope", description = "Use an explicit scope.json document.")
    public abstract val scopeDocument: Property<String>

    @get:Internal
    public abstract val catalog: RegularFileProperty

    @get:Internal
    public abstract val sources: ConfigurableFileCollection

    @TaskAction
    public fun report() {
        val path = catalog.get().asFile.toPath()
        if (sources.isEmpty) AuthoredCatalog.write(path, emptyList())
        val count = AuthoredCatalog.read(path).edits.size
        logger.lifecycle("komust: $count authored edit(s) → $path")
    }
}
