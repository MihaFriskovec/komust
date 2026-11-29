package io.komust.gradle

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

internal data class IrReplayBinding(
    val path: String,
    val start: Int,
    val end: Int,
    val operator: String,
    val token: String,
    val binaryClass: String,
    val kotlinVersion: String,
    val sourceSha256: String,
) {
    fun matchesSource(source: String): Boolean = sourceSha256 == sha256(source)

    fun commandArguments(script: Path, capture: Path, owner: String, active: Boolean): List<String> = listOf(
        "--init-script", script.toString(),
        "-Dkomust.replay.irOwner=$owner",
        "-Dkomust.replay.irManifest=${capture.resolve("ir-manifest.json")}",
        "-Dkomust.replay.irOperator=$operator",
        "-Dkomust.replay.irBinding=${listOf(path, start, end, token, binaryClass).joinToString("\n")}",
        "-Dkomust.replay.irActive=$active",
        "-Dkomust.replay.irKotlinVersion=$kotlinVersion",
    )
}

internal data class ReplayRoute(
    val binding: IrReplayBinding?,
    val reason: String,
    val activationId: String? = null,
)

private data class QualifiedEdit(
    val sourceSha256: String,
    val original: String,
    val replacement: String,
    val operator: String,
    val token: String,
    val binaryClass: String,
)

/*
 * Promotion requires the independently compiled reference and repeated four-program evidence.
 * These source fingerprints come from the frozen ADR 0006 matrix. The syntax and its resolved
 * surroundings both matter, so a matching operator or replacement alone is insufficient.
 */
private val matrix = listOf(
    QualifiedEdit("52e96fc111673aff107f1ff596029b153347b187020a8a7dd0b185d3c05d0613",
        "allowed() && record()", "allowed() || record()", "boolean-logic", "AND_TO_OR", "bench.LogicKt"),
    QualifiedEdit("7634d1e5eff5736bc446ab4eac01bfa757ec09419ef45066ab0cfa2aedc6cf98",
        "1", "0", "constant-boundary", "CONST_MINUS_1", "bench.Reading"),
    QualifiedEdit("32ed87d688626e8e4a9e4661dbfe6e08138c7fa53d2918c552d1d6935ed88bd7",
        "2", "1", "constant-boundary", "CONST_MINUS_1", "bench.SequenceKt"),
    QualifiedEdit("a5c85ccfa594a43cee8d8715cd733f86f0090b5bdbd796345cf5542ec80725c6",
        "readId() ?: defaultId()", "defaultId()", "elvis-default", "ELVIS_TO_DEFAULT", "bench.FallbackKt"),
)

private val ordinaryComparators = mapOf(
    "Aborting" to "242400f4aeb13ea0c3aacc573ddb82e61f49087a54628e62d00e7e15449da9e2",
    "Configured" to "3dfdc50e24cc137a645311cca75cec448e2d0bed2a887a47052930c40b19679e",
    "Direct" to "8dcc670dd1e7c66ef3d003a9572be09beedecd370ac4dcc0b85a5f0642f9407a",
    "Dynamic" to "b30f762c96d6644b48d3dbc5ed3912e43a60f92d2ec9ef23765944940de90cb2",
    "Gated" to "e3ab9d305c49a315de0d416d10ac47aa0400c2d2c422207955281bfbfd17c62c",
    "Integration" to "0b794f08dd8896248e98103d06187d04a041f460355be418b83dff041573df53",
    "JavaSite" to "053913240eb648cfa9a5908bf48ad92250d2a52de055e7a8805c918af7a831bb",
    "Resource" to "0bc603db773eb944eb8de62c3e4549b313fcfd5693c53948db1ea94419617ac4",
    "Survivor" to "3802b911801e1143d2d45bf3bc63e9deff5eae9785369773b4e93a56a1bde179",
    "Tagged" to "118328f14d5b01818e10e5593026ba897f1db2fec926f8b873d103b807b31a7a",
    "Teardown" to "dab50b881843355249ff46cb7a2e086bc0a672926cb40768a3332410e20b87ea",
)

internal fun qualifiedIrRoute(
    edit: ReplayEdit,
    source: String,
    kotlinVersion: String,
    allowExperimentalElvis: Boolean,
): ReplayRoute {
    if (kotlinVersion !in setOf("2.4.0", "2.4.21")) {
        return ReplayRoute(null, "Kotlin $kotlinVersion has no qualified IR replay.")
    }
    val sha256 = sha256(source)
    val qualified = matrix.singleOrNull {
        it.sourceSha256 == sha256 && it.original == edit.original && it.replacement == edit.replacement
    }
    if (qualified?.operator == "elvis-default" && !allowExperimentalElvis) {
        return ReplayRoute(null, "Whole Elvis fallback replay requires experimental operator opt-in.")
    }
    if (qualified != null) {
        return ReplayRoute(IrReplayBinding(edit.replayPath, edit.startOffset, edit.endOffset, qualified.operator,
            qualified.token, qualified.binaryClass, kotlinVersion, sha256), "Frozen matrix source and construct qualified on Kotlin $kotlinVersion.")
    }

    val file = edit.path.substringAfterLast('/').removeSuffix(".kt")
    if (qualifiedComparatorReachSite(edit, source) != null) {
        return ReplayRoute(IrReplayBinding(edit.replayPath, edit.startOffset, edit.endOffset, "relational", "REL_GE_TO_GT",
            "fixture.${file}Kt", kotlinVersion, sha256), "Verified non-inline consumer comparator on Kotlin $kotlinVersion.")
    }

    val reason = when {
        "* " in edit.original && "/ " in edit.replacement -> "The guarded IR division changes evaluation order and zero-divisor behavior."
        "ensureActive()" in edit.original -> "The IR removal span does not match the authored cancellation edit."
        Regex("\\binline\\s+fun\\b").containsMatchIn(source) -> "The downstream inline copies have no qualified IR mapping."
        "@file:JvmName" in source || "@file:JvmMultifileClass" in source -> "The JVM facade or multifile part has no verified binding."
        else -> "No qualified IR evidence for this authored edit and build."
    }
    return ReplayRoute(null, reason)
}

internal fun qualifiedComparatorReachSite(edit: ReplayEdit, source: String): String? {
    val file = edit.path.substringAfterLast('/').removeSuffix(".kt")
    val isQualifiedEdit = ordinaryComparators[file] == sha256(source) &&
        edit.original.count { it == '>' } == 1 && edit.original.count { it == '=' } == 1 &&
        ">=" in edit.original && edit.original.replace(">=", ">") == edit.replacement
    // The consumer's independent probe must also attest the edit digest in each test JVM.
    return file.replaceFirstChar { it.lowercaseChar() }.takeIf { isQualifiedEdit }
}

private fun sha256(source: String): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.toByteArray()))

internal fun verifyIrReplay(
    candidate: ReplayRoute,
    runs: List<ReplayRun>,
    scratch: Path,
): ReplayRoute {
    val binding = candidate.binding ?: return candidate
    val pairs = listOf(
        ReplayStage.ORIGINAL to ReplayStage.IR_INACTIVE,
        ReplayStage.RESTORED to ReplayStage.IR_INACTIVE_CONFIRMATION,
        ReplayStage.LITERAL to ReplayStage.IR_ACTIVE,
        ReplayStage.CONFIRMATION to ReplayStage.IR_ACTIVE_CONFIRMATION,
    )
    val ids = mutableSetOf<String>()
    for ((reference, ir) in pairs) {
        val expected = runs.filter { it.stage == reference }
        val actual = runs.filter { it.stage == ir }
        val log = scratch.resolve(ir.label).resolve("gradle.log")
        val rejection = if (Files.isRegularFile(log)) Files.readAllLines(log).firstOrNull {
            "Duplicate IR activation ID" in it || "authored span" in it || "Unverified file facade" in it ||
                "Unverified JVM binding" in it || "Unqualified Kotlin compiler" in it
        } else null
        if (rejection != null) return ReplayRoute(null, rejection.trim().removePrefix("> "))
        if (actual.isEmpty() || actual.any { !it.observation.complete || it.cutoff != null } ||
            actual.map(::signature) != expected.map(::signature)) {
            return ReplayRoute(null, "Four-program comparison differed or was incomplete for ${ir.label}.")
        }
        val provenUnreached = expected.all { it.observation.reach.visits == 0 } &&
            actual.all { it.observation.reach.visits == 0 }
        val id = verifiedIrCalls(scratch.resolve(ir.label), actual, binding.binaryClass, ir.activeIr,
            allowUnreached = provenUnreached)
            ?: return ReplayRoute(null, "The expected loaded JVM class and activation could not be verified for ${ir.label}.")
        ids.add(id)
    }
    val id = ids.singleOrNull() ?: return ReplayRoute(null, "The activation ID differed between fresh comparisons.")
    return candidate.copy(activationId = id,
        reason = candidate.reason + " Exact span and loaded class verified in repeated fresh comparisons.")
}

private fun signature(run: ReplayRun): List<Any> = listOf(
    run.taskPath, run.exitCode == 0, run.cutoff.orEmpty(),
    run.observation.events.filter(ReplayEvent::terminal)
        .groupingBy { listOf(it.kind, it.id, it.outcome, it.detail) }.eachCount(),
    run.tests.groupingBy { listOf(it.id, it.outcome, it.failure, it.output) }.eachCount(),
    run.observation.reach.visits ?: -1,
    run.observation.reach.observations.groupBy(ReplayVisit::worker).values
        .groupingBy { worker -> worker.map { it.testId to it.detail } }.eachCount(),
)

private fun verifiedIrCalls(
    stage: Path,
    runs: List<ReplayRun>,
    binaryClass: String,
    active: Boolean,
    allowUnreached: Boolean,
): String? {
    val ids = mutableSetOf<String>()
    var reached = false
    for ((index, run) in runs.withIndex()) {
        val binding = stage.resolve("ir-binding-$index.txt")
        if (!Files.isRegularFile(binding)) return null
        val mapped = Files.readAllLines(binding)
        if (mapped.size != 3 || mapped[1] != binaryClass) return null
        ids.add(mapped[0])
        val expected = listOf(binaryClass, mapped[2], mapped[0], active.toString())
        val capture = stage.resolve("task-$index")
        val workerIds = run.observation.events.map(ReplayEvent::worker).toSet()
        for (worker in workerIds) {
            val owner = capture.resolve("ir-owner-$worker.txt")
            val observed = if (Files.isRegularFile(owner)) Files.readAllLines(owner) else emptyList()
            if (observed.isEmpty() || observed.any { it != "$binaryClass\t${mapped[2]}" }) {
                return null
            }
        }
        val traces = Files.list(capture).use { paths ->
            paths.filter { it.fileName.toString().startsWith("ir-calls-") }
                .flatMap { Files.readAllLines(it).stream() }.toList()
        }
        if (traces.any { it.split('\t') != expected }) return null
        reached = reached || traces.isNotEmpty()
    }
    return ids.singleOrNull()?.takeIf { reached || allowUnreached }
}
