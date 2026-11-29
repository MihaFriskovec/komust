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

Source paths are relative to the consumer Gradle root. Offsets are zero-based UTF-16 positions with an exclusive end. The current text must exactly match the specified original. The task runs the selected `Test` task on the original, on a copy with the one edit, then on a fresh copy of the original inputs. Each wrapper run uses `--rerun-tasks --no-build-cache --no-daemon` and disables configuration cache. The task never consults the mutation verdict cache. The outer invocation's `--offline` flag is propagated.

This entry point supports a single module and one existing Gradle `Test` task per invocation. The build must work from a temporary copy without Git metadata, symlinks or included builds. Declared task outputs must stay within the copied project, and build scripts and tests must use project-relative paths for any writes they perform themselves. Test observations come from the selected task's Gradle JUnit XML, using class and test-case names. The comparison stops when the original or restored run is broken or has no passing tests. A completed comparison can contain a failing literal test, identified explicitly in the output.

## Arithmetic observations asserted by the command

| Build | Weak test at `(7, 2)` | Added `exactProduct()` | Separate witness at `(7, 0)` |
| --- | --- | --- | --- |
| Original | Passes with `14` | Passes | Returns `0` after left, right |
| Literal division | Passes with `3` | Fails twice with expected `14`, actual `3` | Throws `ArithmeticException` after left, right |
| Inactive IR | Passes with `14` | Passes | Returns `0` after left, right |
| Active IR control | Passes with `3` | Fails with expected `14`, actual `3` | Returns `1` after right only |

The weak assertion reaches the expression and misses the edit. The active IR control and the literal both fail the strong assertion, but the zero-divisor witness leaves this IR substitution unsupported. The zero-divisor witness runs through its own Gradle Test task and does not participate in the strong or weak test verdict.
