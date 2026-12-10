package io.komust.gradle

import io.komust.scope.AuthoredCatalog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.gradle.api.GradleException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

private val testPath = Regex("(:[A-Za-z0-9_][A-Za-z0-9_.-]*)+")

internal fun MutationTestTask.runVerifiedCampaign() {
    val output = outputDirectory.get().asFile.toPath()
    val report = output.resolve(MutationTestTask.VERIFIED_REPORT)
    if (!verifiedRoot.isPresent || !verifiedStandalone.get()) {
        val reason = "Verified mutation testing requires a standalone Kotlin/JVM Gradle build."
        writeCampaignReport(report, verifiedTestTasks.get(), emptyList(), complete = false,
            reason = reason, status = ReplayStatus.UNSUPPORTED)
        throw GradleException(reason)
    }
    if (tests.isPresent) throw GradleException("Verified mutation testing uses the full configured Test tasks.")
    val tasks = verifiedTestTasks.get().ifEmpty { listOf(verifiedOwner.get().removeSuffix(":") + ":test") }
        .map { ":" + it.trim().removePrefix(":") }
    if (tasks.any { !it.matches(testPath) } || tasks.distinct().size != tasks.size) {
        throw GradleException("Verified mutation testing requires distinct Gradle Test task paths.")
    }

    val priority = replayPriority(verifiedPriority.orNull, tasks)
    val timeout = replayTimeout(verifiedTimeout.orNull)
    val reuseEnabled = reuseVerifiedVerdict.getOrElse(false) && !noCache.getOrElse(false) &&
        priority == null && timeout == null
    val root = verifiedRoot.get().asFile.canonicalFile.toPath()
    val outputs = verifiedBuildOutputs.get().map { Path.of(it).toFile().canonicalFile.toPath() }.toSet()
    val cache = if (reuseEnabled) ReplayVerdictReuse(output.resolve("verdict-cache")) else null
    val catalog = verifiedCatalog.singleFile.toPath()
    val findings = mutableListOf<JsonObject>()
    val authored = if (Files.isRegularFile(catalog)) AuthoredCatalog.read(catalog).edits else emptyList()
    if (verifiedReachSite.isPresent && authored.size != 1) {
        throw GradleException("--reach-site requires a scope containing exactly one authored edit.")
    }
    var completeCampaign = true
    writeCampaignReport(report, tasks, findings, authored.isEmpty())
    val repository by lazy { replayRepository(root) }
    for (site in authored) {
        val id = site.id
        val edit = site.toReplayEdit(root, repository)
        val scratch = Files.createTempDirectory("komust-verified-replay-")
        val runs = mutableListOf<ReplayRun>()
        var inputs: ReplayInputs? = null
        var stopped: Exception? = null
        val source = Files.readString(root.resolve(edit.replayPath))
        var route = qualifiedIrRoute(edit, source, kotlinVersion.get(),
            allowExperimentalElvis = site.operator == "elvis-default")
        val reuse = cache.takeIf { route.binding == null }
        var result = ReplayResult()
        try {
            result = LiteralReplay(root, scratch, tasks, verifiedOffline.get(), outputs,
                reachSite = verifiedReachSite.orNull ?: qualifiedComparatorReachSite(edit, source), rebuildTasks = verifiedRebuildTasks.get(),
                testTimeoutSeconds = timeout, priority = priority, verdictReuse = reuse,
                irBinding = route.binding, projectProperties = verifiedProjectProperties.get(),
                systemProperties = verifiedSystemProperties.get(),
                maxWorkers = verifiedMaxWorkers.orNull,
            ).replay(edit, { inputs = it }, runs::add)
        } catch (failure: Exception) {
            stopped = failure
            if (failure !is ReplayTimeoutException || failure.stage == ReplayStage.ORIGINAL) throw failure
        } finally {
            val interrupted = Thread.interrupted()
            try {
                route = verifyIrReplay(route, runs, scratch)
                val backend = if (route.binding == null) "literal" else "ir"
                val verdict = result.reuse?.verdict ?: replayVerdict(edit, runs, stopped, route)
                val replayPath = "verified/$id/replay.json"
                val replay = output.resolve(replayPath)
                val evidence = writeReplayReport(replay, edit, tasks, inputs, runs, verdict, priority, timeout,
                    reuse = result.reuse, cacheEnabled = reuse != null, inputProof = result.proof, route = route)
                if (result.reuse == null) {
                    val complete = stopped == null && runs.isNotEmpty() && runs.all { it.observation.complete }
                    reuse?.record(edit.witnessFingerprint(), result.proof, verdict, evidence, complete)
                }
                findings.add(buildJsonObject {
                    put("edit", JsonObject(evidence.getValue("edit").jsonObject + mapOf(
                        "sourceSet" to JsonPrimitive(site.sourceSet),
                        "operator" to JsonPrimitive(site.operator),
                        "tier" to JsonPrimitive(site.tier),
                    )))
                    put("backend", backend)
                    put("routingReason", route.reason)
                    put("verdict", evidence.getValue("verdict"))
                    put("provenance", evidence.getValue("provenance"))
                    put("evidence", replayPath)
                })
                completeCampaign = completeCampaign && stopped == null && verdict.cutoff == null
                writeCampaignReport(report, tasks, findings, completeCampaign && findings.size == authored.size)
                logger.lifecycle("komust: ${edit.path} [${edit.startOffset}, ${edit.endOffset}) $backend ${verdict.status}: ${route.reason}")
            } finally {
                runCatching { deleteReplayTree(scratch) }.onFailure {
                    logger.warn("komust: could not remove $scratch", it)
                }
                if (interrupted) Thread.currentThread().interrupt()
            }
        }
    }
    logger.lifecycle("komust: verified mutation report → $report")
}

internal fun initializeVerifiedCampaignReport(file: Path) {
    writeCampaignReport(file, emptyList(), emptyList(), complete = false,
        reason = "Authored edit discovery has not completed.")
}

private fun writeCampaignReport(
    file: Path,
    tasks: List<String>,
    findings: List<JsonObject>,
    complete: Boolean,
    reason: String? = null,
    status: ReplayStatus? = null,
) {
    val report = buildJsonObject {
        put("schemaVersion", 1)
        put("complete", complete)
        if (reason != null) put("reason", reason)
        if (status != null) put("status", status.name)
        put("tasks", buildJsonArray { tasks.forEach { add(it) } })
        put("findings", buildJsonArray { findings.forEach { add(it) } })
    }
    Files.createDirectories(file.parent)
    val temporary = Files.createTempFile(file.parent, "verified-", ".tmp")
    try {
        Files.writeString(temporary, Json { prettyPrint = true }.encodeToString(report) + "\n")
        Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(temporary)
    }
}
