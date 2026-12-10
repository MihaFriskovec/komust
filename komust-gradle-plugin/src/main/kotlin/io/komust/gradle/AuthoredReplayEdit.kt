package io.komust.gradle

import io.komust.scope.AuthoredCatalog
import io.komust.scope.AuthoredEdit
import io.komust.scope.ScopeResolutionException
import io.komust.scope.ScopeResolver
import org.gradle.api.GradleException
import java.io.IOException
import java.nio.file.Path

internal fun readAuthoredReplayEdit(catalog: Path, id: String, gradleRoot: Path): ReplayEdit {
    val edits = try {
        AuthoredCatalog.read(catalog).edits
    } catch (error: IOException) {
        throw GradleException("Could not read $catalog. Run mutationDiscover in the requested scope first.", error)
    } catch (error: IllegalArgumentException) {
        throw GradleException("Could not read $catalog. Run mutationDiscover to recreate the catalog.", error)
    }
    val edit = edits.singleOrNull { it.id == id }
        ?: throw GradleException("No authored edit '$id' in $catalog. Run mutationDiscover to list the scoped edits.")
    val root = gradleRoot.toRealPath()
    return edit.toReplayEdit(root, replayRepository(root))
}

internal fun replayRepository(root: Path): Path = try {
    ScopeResolver().repositoryRoot(root).toRealPath()
} catch (_: ScopeResolutionException) {
    root
}

internal fun AuthoredEdit.toReplayEdit(root: Path, repository: Path): ReplayEdit {
    val relative = Path.of(path)
    val source = repository.resolve(relative).normalize()
    if (relative.isAbsolute || !source.startsWith(root) || !source.startsWith(repository)) {
        throw GradleException("Authored edit '$id' is outside the replay build: $path")
    }
    return ReplayEdit(
        path, startOffset, endOffset, original, replacement, id, module, declaration,
        replayPath = root.relativize(source).joinToString("/"),
    )
}
