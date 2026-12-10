# Verified Kotlin/JVM mutation testing

Run `./gradlew mutationTest --verified --all` to discover authored Kotlin edits and replay each against the consumer’s ordinary Gradle `Test` tasks. Supply `--files`, `--scope`, or `--since` to select a narrower scope. The task defaults to the owning project’s `test` task. Use the following Kotlin DSL to enable verified mode and include additional test tasks, in order.

```kotlin
komust {
    verifiedTestTasks.set(listOf(":app:test", ":app:integrationTest"))
}
```

Verified replay currently requires a standalone JVM Gradle build with an executable wrapper and in-project build directories. It isolates source changes in copied builds and rebuilds affected downstream JVM consumers. Each task uses its configured Gradle test classpath, filters, properties, resources, and lifecycle. Run `mutationTest` without verified mode for the legacy engine and its report format.

The owning project writes `build/komust/verified-report.json`. Each finding records the authored identity, exact span, chosen backend, routing reason, and consumer verdict. The finding links to its `verified/<id>/replay.json`, which contains the individual task and JUnit outcomes. A baseline that fails, runs no tests, or times out stops the campaign. A timed-out edit keeps its partial evidence and subsequent edits use fresh workers. The campaign remains marked incomplete. A surviving literal candidate requires an exact expression witness and a complete independent confirmation. Use `--reach-site` for a single discovered edit with the corresponding verified witness. Campaigns automatically request known, source-qualified comparison witnesses and report unknown reach when a test JVM cannot attest the exact edit.

Use `--prioritize-test TASK=PATTERN` for an initial focused replay while keeping the full declared suites, or `--test-timeout-seconds` for a per-task deadline. An opt-in `--reuse-verified-verdict` allows a literal verdict cache hit when the recorded consumer inputs match. The report includes cache provenance. Use `--no-cache` for a fresh control.

## IR eligibility

The default frozen matrix admits the measured short-circuit AND → OR, the delegate’s missing-key default 1 → 0, and the sequence’s `take(2)` → `take(1)`. Experimental operator opt-in also admits the measured whole Elvis fallback. This gives three of 17 benchmark edits by default and four of 17 with the option enabled. The eight-entry authored catalog covers one and two of those IR-eligible edits, respectively. The eleven qualified non-inline comparison sites belong to a separate consumer replay set. Use `komust.operators.enable("relational")` to discover the optional `>=` → `>` edit. Other contexts and public inline declarations use literal replay.

An IR candidate must have the recorded source fingerprint and the exact patch. The compiler version needs to match the qualified build, and the dedicated compilation’s manifest must bind the authored offsets to one activation ID and the expected JVM class. Each configured test task uses the verified instrumented Kotlin classes at the ordinary classes directory’s position in its classpath. Test JVMs record the running class and code-source location at the guard. Komust compares original with inactive IR and the independent literal build with active IR in fresh executions. Once those runs agree, the finding links to the active IR evidence. Missing evidence or disagreement sends the finding to literal replay and records the reason. Rerun the qualification before promoting another source construct or compiler version.

`mutationReplay --qualified-ir` requests the same comparisons for a single explicit benchmark edit. See [literal replay](literal-replay.md) for source span options and [the authored catalog fixture](../qualification/authored-catalog/README.md) for the full reference matrix.

The [compiler and upstream qualification report](kotlin-jvm-upstream-qualification.md) documents the pinned comparisons and reproduction commands.
