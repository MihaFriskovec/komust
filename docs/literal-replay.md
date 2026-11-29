# Replay one Kotlin/JVM source edit

Run the checked-in arithmetic experiment from the Komust repository with a JDK 21 and Python 3 on a POSIX host.

```bash
./scripts/verify-literal-replay
```

The command builds Komust artifacts into a local test repository, copies the one-module fixture and the pinned wrapper to a temporary consumer, and runs the fixture's existing Gradle Test tasks. Its output includes the checkout revision, wrapper and runtime pins, test results, exact patch and source span, input fingerprints, and controls. Keep standard output to retain the evidence for a run.

## Consumer entry point

In a standalone Kotlin/JVM build that applies `io.komust`, use its own wrapper. Here is an example using the arithmetic fixture’s offsets.

```bash
./gradlew mutationReplay --test-task :test \
  --source src/main/kotlin/example/Math.kt --start-offset 537 --end-offset 542 \
  --original 'a * b' --replacement 'a / b'
```

For a standalone build with several projects, invoke replay on the project that owns the edited source and pass the fully qualified test task paths in order. The suites use their configured classpaths, JVM properties, resources, filters and lifecycle.

```bash
./gradlew :app:mutationReplay --test-tasks :app:test,:app:integrationTest,:client:test \
  --source app/src/main/kotlin/sample/Counter.kt --start-offset 120 --end-offset 122 \
  --original '>=' --replacement '>'
```

Source paths are relative to the Gradle root. Offsets use zero-based UTF-16 indices and an exclusive end. The current text must match the specified original. Komust runs the declared tasks against fresh copies of the original and edited build. It independently repeats eligible literal findings and rechecks the original. The wrapper forces task execution, uses fresh test JVMs, turns off build and configuration caches, and propagates the outer `--offline` flag. If a declared task fails, Gradle can still execute the other independent declared tasks and report their evidence.

The consumer build must run from a temporary copy without Git metadata, symlinks or included builds. Declared task outputs must stay within the copied project. The JUnit Platform observer is appended to the selected test runtime classpath and writes events from the consumer's actual test JVMs. The comparison stops before editing if the original fails or any requested test task executes no passing leaves.

## Auditing a verdict

`build/komust/replay.json` in the root project records the requested edit, input digest, toolchain hints, declared paths, stage runs and verdict. It uses its own integer `schemaVersion` and is produced by `mutationReplay`. Each JUnit Platform event has an owning task and worker, unique ID, kind and outcome. Failures and aborts include their exception signature. The event's `artifact` gives the test class code source when available. A qualified expression witness also records its production caller's loaded artifact. Failure attribution points to the actual leaf or lifecycle container, including a class failure after successful test methods.

A reproducible failure at an eligible event can establish `KILLED`. `SURVIVED` requires exact reach in both complete literal executions. `UNCOVERED` requires a complete witness proving zero visits. An abort, unknown reach, divergent opportunities or a cutoff can leave the verdict `INCONCLUSIVE`. A Kotlin compilation error in the edited build is reported as `INVALID`. A test framework without compatible execution events is `UNSUPPORTED`. A red or empty original is `BASELINE_FAILED`. The report retains captured events when a run stops, and the verdict has a separate nullable `cutoff` field.

### Exact reach witness

The checked-in comparator fixture uses `--reach-site` with independently qualified probes. Before enabling a witness, verify that its marker is evaluated exactly when the edited expression is evaluated, including short-circuit paths. Zero visits require a ready and done record from every observed test plan. A source line hit alone leaves the report's visit count null.

For this fixture, the observer makes `komust.replay.eventDirectory`, `komust.replay.reachSite` and `komust.replay.reachEdit` available to the test JVM. The witness verifies the edit identifier against its frozen mapping. The identifier is a SHA-256 digest of path, start offset, end offset, original text and replacement, in UTF-8 with NUL separators. The witness writes `reach-<pid>.tsv` with Base64-encoded fields. Plan boundary records contain `READY` or `DONE`, the site, and the edit digest. A `VISIT` record adds the active JUnit event ID, loaded caller artifact and observed operand to those fields.

Run all eleven checked-in comparator cases with `./scripts/verify-consumer-replay`.

## Prioritizing a test and setting a deadline

Use `--prioritize-test :app:test=suite.SelectionTest.produce` to try a pinned test or a coverage hint first. Komust passes the pattern to the consumer’s Gradle `Test` task with `--tests`, so the task’s configured filters, tags and JVM settings still apply. The report records the focused run as `PRIORITY`. The declared tasks then run in full, in their configured order, to establish the verdict. The ordered fixture demonstrates why both runs matter. The producer reaches the changed expression and passes, then the full suite runs its verifier, which detects the changed result.

`--test-timeout-seconds 3` sets a separate budget for each declared `Test` task, measured while that task is executing. Gradle setup and compilation before the task starts are outside the budget. Komust terminates the timed-out wrapper and its descendant JVMs, records captured events and the cutoff, and gives the next replay a fresh process. An independent, reproducible failure can remain `KILLED` when restoration is cut off. A run cut off before any assertion is confirmed records `INCONCLUSIVE` and its deadline. Increase the budget on a fresh replay to let a finite delayed assertion finish.

Run `./scripts/verify-shortcut-replay` to replay both historical seeds over eight exact edits with the ordinary tasks, check the focused selection and ordered verifier, and compare the short deadline with a fresh run that reaches the delayed assertion.

## Public inline declarations

In a multi-project build, replay includes the owning project's ordinary Kotlin JVM main compilation and the main compilations of downstream Kotlin JVM projects connected by declared project compile dependencies. Each runs against the isolated stage inputs. The report records their paths and outcomes. If a required project cannot rebuild, the comparison reports the affected module and reason. The report keeps one edit at its authored source span and associates the observed test output with that edit.

Run `./scripts/verify-inline-replay` for the three-module public inline example. It checks both callers in one JUnit JVM, records the code source and class digest of each loaded caller, and verifies clean and precompiled builds. The mixed control loads an original right caller alongside the edited left caller. The stock IR control activates the compiler switch in the woven library while the consumers load ordinary caller artifacts.

## Arithmetic observations asserted by the command

| Build | Weak test at `(7, 2)` | Added `exactProduct()` | Separate witness at `(7, 0)` |
| --- | --- | --- | --- |
| Original | Passes with `14` | Passes | Returns `0` after left, right |
| Literal division | Passes with `3` | Fails twice with expected `14`, actual `3` | Throws `ArithmeticException` after left, right |
| Inactive IR | Passes with `14` | Passes | Returns `0` after left, right |
| Active IR control | Passes with `3` | Fails with expected `14`, actual `3` | Returns `1` after right only |

The weak assertion reaches the expression and misses the edit. The active IR control and the literal both fail the strong assertion, but the zero-divisor witness leaves this IR substitution unsupported. The zero-divisor witness runs through its own Gradle Test task and does not participate in the strong or weak test verdict.

## Reusing a verified verdict

Pass `--reuse-verified-verdict` only for a closed-input build whose test results depend on the copied project, the declared Gradle Test tasks and their resolved inputs. Tests that depend on the wall clock, uncontrolled randomness, live services, or undeclared files need fresh execution. Use `mutationTest --verified --no-cache` for a fresh control.

Komust checks the exact edit, the project snapshot and the configured test inventory. It resolves the original and patched builds, then hashes their declared Test inputs, effective test configuration, runtime classpaths, resources and toolchains. A changed input or a fingerprint Komust cannot verify falls through to the fresh full suite. An incomplete observation, including a cutoff after a confirmed kill, produces no reusable verdict.

A report's `provenance.verdictCache` records `DISABLED`, `UNVERIFIED`, `MISS` or `HIT`. A hit has no fresh test task executions and links to the immutable evidence that established the verdict. Gradle's task-level up-to-date status appears in Gradle's output. To compare both cache modes against experiment 6, run `scripts/verify-verdict-reuse --offline` with JDK 21.
