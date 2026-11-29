package io.komust.gradle

import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

internal data class ReplayEvent(
    val worker: String,
    val kind: String,
    val id: String,
    val displayName: String,
    val outcome: String,
    val detail: String,
    val artifact: String,
) {
    val terminal: Boolean get() = kind != "PLAN" && outcome != "STARTED"
}

internal data class ReplayVisit(
    val worker: String,
    val testId: String,
    val artifact: String,
    val detail: String,
)

internal data class ReplayReach(
    val site: String?,
    val editSha256: String?,
    val visits: Int?,
    val observations: List<ReplayVisit>,
)

internal data class ReplayObservation(
    val events: List<ReplayEvent>,
    val complete: Boolean,
    val reach: ReplayReach,
)

internal fun readReplayObservation(capture: Path, reachSite: String?, witnessFingerprint: String): ReplayObservation {
    val raw = Files.list(capture).use { paths -> paths.sorted().toList() }
    val eventFiles = raw.filter { it.fileName.toString().startsWith("events-") }.associateWith(::readFields)
    val events = eventFiles.flatMap { (path, file) ->
        val worker = path.fileName.toString().removePrefix("events-").removeSuffix(".tsv")
        file.rows.filter { it.size == 6 }.map { fields ->
            ReplayEvent(worker, fields[0], fields[1], fields[2], fields[3], fields[4], fields[5])
        }
    }
    val eventWorkers = events.groupBy { it.worker }
    val complete = eventWorkers.isNotEmpty() && eventWorkers.size == eventFiles.size &&
        eventFiles.values.all { file -> file.valid && file.rows.all { it.size == 6 } } &&
        eventWorkers.values.all { worker ->
            val plans = worker.filter { it.kind == "PLAN" }
            val started = worker.filter { it.outcome == "STARTED" && it.kind != "PLAN" }
            val finished = worker.filter { it.terminal && it.outcome != "SKIPPED" }
            plans.isNotEmpty() && plans.map { it.outcome }.chunked(2).all { it == listOf("STARTED", "FINISHED") } &&
                started.groupingBy { it.kind to it.id }.eachCount() ==
                finished.groupingBy { it.kind to it.id }.eachCount()
        }
    val probes = if (reachSite == null) emptyMap() else eventWorkers.keys.associateWith { worker ->
        val path = capture.resolve("reach-$worker.tsv")
        if (Files.isRegularFile(path)) readFields(path) else null
    }
    val ready = listOf("READY", reachSite, witnessFingerprint)
    val done = listOf("DONE", reachSite, witnessFingerprint)
    fun isVisit(row: List<String>): Boolean =
        row.size == 6 && row[0] == "VISIT" && row[1] == reachSite &&
            row[2] == witnessFingerprint && row[4].isNotBlank()

    val visits = probes.flatMap { (worker, file) ->
        file?.rows.orEmpty().filter(::isVisit).map { ReplayVisit(worker, it[3], it[4], it[5]) }
    }
    val witnessed = complete && probes.isNotEmpty() && probes.all { (worker, file) ->
        val plans = eventWorkers.getValue(worker).count { it.kind == "PLAN" && it.outcome == "STARTED" }
        file != null && file.valid &&
            file.rows.count { it == ready } == plans && file.rows.count { it == done } == plans &&
            file.rows.all { it == ready || it == done || isVisit(it) }
    }
    return ReplayObservation(events, complete,
        ReplayReach(reachSite, witnessFingerprint.takeIf { reachSite != null }, visits.size.takeIf { witnessed }, visits))
}

private data class CaptureFile(val valid: Boolean, val rows: List<List<String>>)

private fun readFields(path: Path): CaptureFile {
    // Preserve complete rows alongside a truncated final record after a cancellation.
    val decoder = Base64.getDecoder()
    val text = Files.readString(path)
    val records = text.substringBeforeLast('\n', "").lineSequence().filter(String::isNotEmpty).map { line ->
        runCatching { line.split('\t').map { String(decoder.decode(it), Charsets.UTF_8) } }.getOrNull()
    }.toList()
    return CaptureFile(text.endsWith('\n') && records.none { it == null }, records.filterNotNull())
}
