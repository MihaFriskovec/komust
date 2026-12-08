# Kotlin/JVM compatibility and upstream qualification

The reference for each of the three scoped upstream edits is its ordinary Gradle `:test` task on independently compiled original and literal Kotlin. Full upstream module runs have separate source pins, Gradle tasks, and timing samples. The historical controls used the stock engine. The integrated runs use the verified single-edit entry point and the ordinary test tasks.

## Reproduce the runs

Use Python 3, JDK 21 and the repository wrapper (Gradle 9.7.1). Stage the Komust plugin and dependencies for the revision being measured.

```sh
./gradlew --max-workers=1 publishAllPublicationsToTestMavenRepository

python3 qualification/upstream-replay/run.py \
  --evidence /tmp/komust-upstream-240 --kotlin 2.4.0 --repeat
```

Use a new evidence directory for each invocation. Use `--project okio`, `--project spring`, or `--project coroutines` to run one fixture. `--plan` validates the checked-in original sources, witnesses and all three literal patches against their archived hashes without Gradle. `--archive path/to/version-evidence.zip` also checks the historical archive checksum. Use `--offline` after warming dependency caches. Use `--maven-repo` and `--komust-version` for a staged publication of the exact revision. Use `--kotlin 2.4.21` or `--kotlin 2.5.0` for the release compatibility checks. The wrapper runs one project at a time. Each request uses `mutationReplay --qualified-ir --test-task :test` and the project's frozen zero-based, end-exclusive UTF-16 offsets. An inventory invocation runs `mutationDiscover --all compileKomustKotlin --continue` separately. Use `--inventory-only` to retry it without repeating the replay.

Each evidence directory contains the exact Gradle arguments, wrapper log, raw stage JUnit XML, test root and JVM information, public replay report, authored catalog and mutation manifest when available. The inventory hashes the actual woven class. The witnesses record the loaded production class, code source, classfile major and observed behavior. The `samples.json` files contain only samples that passed those replay checks. A failed or partial run preserves the files that exist and reports the failure in `incomplete.json`. `--repeat` measures a clean request, an unchanged warm request and a warm request after a test helper source change that emits a marker while leaving the assertions intact. The isolated replay stages still compile and run their tasks on each request. Timing covers the wrapper process through completion and excludes the separate inventory step. RSS is the sampled sum for the wrapper and live descendants, in KiB. Samples occur approximately every 100 ms. A missing observation is recorded as null. Detached processes can fall outside that tree and shared memory can be counted more than once.

The preserved historical `version-evidence.zip` is under `build/kotlin-version-experiment/` in the original experiment checkout. Its SHA-256 is `94ef166e337bf7bfc66d793b334f92d3d711cd5282dd8bf64c96506333155ecb`. The archive contains the measured historical report, pinned and adapted sources, reproduction scripts, Gradle logs, XML and manifests. A CRC check verified all 10,016 entries. For historical reruns, extract it under `build/kotlin-version-experiment/` in a scratch Komust checkout. Follow the archived README for `setup.py`, `bench.py`, `binary.py`, `incremental.py` and the two fixture matrices. Provide the pinned toolchains at the paths used by the scripts. The scripts vary by phase and include their own outputs. Keep this scratch separate from the preserved archive.

## Existing Gradle modules

The following checks ran ordinary tests and Komust against local checkouts of
the upstream builds on Gradle 9.9.3 and JDK 24. Each run applied Komust by
plugin ID via the staged Maven repository and selected one production file.

| Upstream revision and Gradle module | Local build adjustments | Ordinary tests passed | Scoped mutants killed |
| --- | --- | ---: | ---: |
| [detekt `cf6c1af`](https://github.com/detekt/detekt/commit/cf6c1afdaacabf22dc621c376ce128da4b9f193c), `:detekt-utils` | Kotlin 2.5.0. Changed the module's JVM target from 17 to 24 and disabled predictive test selection for the qualification. The Java 17 compile classpath cannot consume Komust's JVM 21 artifact. | 23 | 8/8 in `PathFilters.kt` |
| [http4k `c2e7f11`](https://github.com/http4k/http4k/commit/c2e7f11a88be410fff1cf02d38360fc48f96b9c2), `:http4k-config` | Updated the Kotlin version catalog pin to 2.4.21 and used the module's JVM 21 target. | 51 | 2/2 in `Port.kt` |

Use the module's `test` task followed by `mutationTest --files` with the
repository-relative production path. The paths used were
`detekt-utils/src/main/kotlin/dev/detekt/utils/PathFilters.kt` and
`core/config/src/main/kotlin/org/http4k/config/Port.kt`.

### Hoplite on Gradle 8

[Hoplite 2.9.0](https://github.com/sksamuel/hoplite/commit/502e9800cac34314296cba8b93a50c75cd666084)
passed both original `PortValidatorTest` tests on Gradle 8.14.8, JDK 24,
Kotlin 2.4.21 and Kotest 6.1.4. The local build loaded only `:hoplite-core`
and compiled only that spec. The production file and spec were unchanged.

Verified replay reported `KILLED` when changing the upper-bound comparison
in `PortValidator.kt` from `>` to `<=`. From the adapted upstream checkout,
with Komust applied in `:hoplite-core`, run:

```bash
./gradlew :hoplite-core:mutationReplay \
  --source hoplite-core/src/main/kotlin/com/sksamuel/hoplite/resolver/validator/PortValidator.kt \
  --start-offset 716 --end-offset 717 --original '>' --replacement '<=' \
  --test-task :hoplite-core:test
```

In this Kotest build, JUnit Platform found no tests from the compiled
classpath root and ran both tests when asked to rerun an individual test ID.
Automatic `mutationTest` could not attribute coverage to individual tests.
Verified replay exercised the original Kotest spec through Hoplite's Gradle
`Test` task.

## Historical compiler controls

| Komust source | Kotlin | Binary and source evidence | Default | Expanded | Catalog default / expanded |
| --- | --- | --- | ---: | ---: | ---: |
| `f683b7d088959574320d2c7df3606dcb91a31f43` | 2.4.0 | Loaded and built | 3/17 | 4/17 | 1/8 · 2/8 |
| `e161f6b260e64aa3b43c3555a48971a80841540f` | 2.4.0 | Loaded and built | 3/17 | 4/17 | 1/8 · 2/8 |
| `e161f6b` plus the archived upgrade patch | 2.4.21 | The 2.4.0 binary loaded in a CLI probe. The source rebuild needed the opt-in below. | 3/17 | 4/17 | 1/8 · 2/8 |

A version-only source rebuild failed with `OPT_IN_USAGE_ERROR`. The successful rebuild added `@OptIn(org.jetbrains.kotlin.config.MessageCollectorAccess::class)` to `KotlinIrCompat.pluginDiagnostics`. The archived `compiler-upgrade.patch`, `upgrade-online.log` and `binary/*` separate the rebuild diagnostic from the binary-load result. All four CLI probe manifests have six entries and SHA-256 `dad4310323e9c5eb6520efd699429c04b217e38424f260c283bdc67e04f25ea8`. The wider 2.4.21 stock matrix used the rebuilt plugin.

The three historical fixture systems agree on normalized authored identities, offsets, values, exceptions, effects, and ordinary weak/strong verdicts. Their normalized audit hash is `d273b1383d35fa2d08460a7a2b383c83be599277a8d54fe7cccf4ac776dda5ff`. The same-coordinate manifests had 47 default and 50 expanded entries, including the same historical mismatches. Division still returned 1 at zero under direct IR activation. The cancellation deletion reached lines 8–11. Neither inline caller changed under IR at the boundary. Activating the colliding IDs in same-name sources still changed both files. The default qualifying edits were the measured conjunction, delegated missing-key default and sequence limit. The expanded set added whole Elvis fallback. These are historical experimental qualifications from `fixture-summary.json` and `matrix/*/evidence/`.

## Three scoped upstream changes

| Upstream pin and source | Authored patch in scoped source, UTF-16 | JVM class | Historical ordinary evidence |
| --- | --- | --- | --- |
| Okio `4df5c8ceed5ff3a3491b71c44a3ae07560a11946`, `Path.kt:253` | `==` → `!=` at [7587, 7589) | `okio.internal.-Path` | `relativeUnixDot()` saw `../Users/jesse/hello.txt` instead of `Users/jesse/hello.txt`. `samePath()` still passed. |
| Spring `df817364b2957f8bf0203f376d1333585e585e12`, `WebTestClientExtensions.kt:79` | `object : ParameterizedTypeReference<E>() {}` → `E::class.java` at [960, 1003) | `org.springframework.test.web.reactive.server.WebTestClientExtensionsKt` | `nullableNestedList()` saw raw `List` through the `Class` overload where the original used `List<? extends String>` through a type token. |
| kotlinx.coroutines `997d2f231fa0a857579f1c370e930a9c1dedd8e5`, `Errors.kt:84` | `==` → `!=` at [661, 663) | `kotlinx.coroutines.flow.FlowKt__ErrorsKt` | `upstreamCancellation()` saw `[false, false, false, true]` where the original returned `[false, false, true, false]`. |

The scoped Gradle consumers preserve the Kotlin expressions, line numbers and relevant JVM facade annotations. The Okio adaptation removes a Native-only annotation and calls the inline helper through a same-file bridge. Spring and coroutines preserve the declaration with a small JVM entry point. Surrounding code comes from Okio JVM 3.9.1, Spring Test and WebFlux 7.0.9, and coroutines core JVM 1.10.2. The Okio bridge measures that compiled copy. The ordinary upstream JVM suite exercised its own callers.

In each stock version, the three original scoped suites were green and each literal had one failing test. Automatic faithful verdict coverage was **0/3**, with **3/3** requiring literal replay. Okio and coroutines activated correctly when driven directly, but the engine selected zero mutant tests. Okio's stock manifest named `okio.internal.PathKt`; binding `okio.internal.-Path` in the input manifest recovered its kill. Coroutines' stock manifest named `kotlinx.coroutines.flow.ErrorsKt`; binding `kotlinx.coroutines.flow.FlowKt__ErrorsKt` still selected zero tests. Spring had no corresponding stock mutant. Raw inputs and corrections are in `facades.json`, `repair-probe/` and `measure/` in the historical archive.

### Integrated build

The first integrated Gradle plugin was staged from Komust `4862626fa9641d563ab4b8c94eacedde662ea98b`. The coroutines retry used reviewed integration revision `99945ad6de0c74b3466ee59713cc30a9ee58eb2a`. Both Gradle plugin binaries were built on Kotlin 2.4.0. The scoped runs used Gradle 9.7.1 and test JDK 21.0.7. Each completed replay ran the ordinary `:test` task four times. Original and restored passed, and the independently compiled literal and confirmation failed the same pinned witness. Each executed test loaded its stated production JVM class from the stage's `build/classes/kotlin/main`. The tested Kotlin JVM target was 21 (classfile major 65). Gradle registered `build/classes/kotlin/test` and `build/classes/java/test` as test roots.

| Kotlin consumer | Scoped project | Evidence and routing | Clean s / peak RSS KiB |
| --- | --- | --- | ---: |
| 2.4.0 | Okio | `KILLED`, `relativeUnixDot()`. Literal fallback for downstream inline copies without a qualified IR mapping. | 114.948 / 1,376,448 |
| 2.4.0 | Spring | `KILLED`, `nullableNestedList()`. Literal fallback for downstream inline copies without a qualified IR mapping. | 104.711 / unavailable |
| 2.4.0 | kotlinx.coroutines | Incomplete. No tests executed before the volume ran out of space while writing the replay report. | — |
| 2.4.21 | kotlinx.coroutines retry | `KILLED`, `upstreamCancellation()`. Literal fallback because no JVM facade or multifile part binding was verified. | 142.789 / 1,484,992 |

The two integrated revisions published faithful verified verdicts for all three distinct scoped edits, with 3/3 literal fallbacks. The stock scoped score was 0/3. The first 2.4.21 attempt preserved a passing original and two independent literal failures, then ran out of disk during restoration. The completed retry reproduced the same four-value traces, restored the passing original and published the verdict with no cutoff. The integrated Kotlin 2.4.21 consumer used Gradle and compiler plugin binaries built on Kotlin 2.4.0. The separate source rebuild on 2.4.21 and full per-version authored matrix remain historical controls.

The Okio inventory emitted 314 stock mutation records. Its equality record `Path.kt:253:7:EQ_TO_NE#0` records `okio.internal.PathKt` and the encompassing span [7575, 7593). The woven and loaded class was `okio.internal.-Path` and the authored operator was at [7587, 7589).

The first Spring inventory stopped during `:compileKomustDiscoveryKotlin` at a Gradle cache-lock exception. The retry with the `42548f0` compiler binary completed discovery and weaving on Kotlin 2.4.0 in 30.824 s, with zero authored edits and zero stock mutation records. It verified `org.springframework.test.web.reactive.server.WebTestClientExtensionsKt` (major 65). The type-token replacement at [960, 1003) was supplied explicitly for the earlier ordinary replay.

On `99945ad`, the coroutines inventory completed `:compileKomustKotlin` on Kotlin 2.4.21 with seven mutation records. Its equality record `Errors.kt:84:12:EQ_TO_NE#0` points to `kotlinx.coroutines.flow.ErrorsKt` and [622, 676). The ordinary tests loaded `kotlinx.coroutines.flow.FlowKt__ErrorsKt` and the explicitly requested operator spans [661, 663). The separate `:compileKomustDiscoveryKotlin` task failed with `IrGenerationExtensionException: Extensions storage is not registered` in the nested Kotlin compiler environment.

Commit `42548f0a465468efcdcf804290474b0a816623c3` initializes isolated extension storage for the nested compiler. With that one compiler plugin replacement, the exact Kotlin 2.4.21 coroutines inventory completed both Gradle tasks and wrote seven stock mutation records and one default authored edit. The actual woven class was `kotlinx.coroutines.flow.FlowKt__ErrorsKt` (major 65). The catalog proposes a disjunction-to-conjunction change in the guard `job == null || !job.isCancelled` at [565, 596). The qualified equality at [661, 663) was supplied explicitly in each replay. This run verifies that the compiler plugin built on 2.4.0 loads into the 2.4.21 compiler for both weaving and authored discovery.

### Local stable rehearsal

The staged `0.1.0` rehearsal completed all three scoped replays using Kotlin
2.5.0, Gradle 9.7.1, a JDK 24 Gradle JVM, and a JDK 21 test toolchain. Each
literal edit was killed by its pinned witness. The same test failed in
confirmation and passed with the original source restored. Discovery and
mutation compilation also completed for each specimen, including Spring's
empty authored catalog.

### Integrated equivalent-outcome cost

The `--repeat` coroutines series used Kotlin 2.4.21 and the same immutable `99945ad` Maven artifacts for every request. All three requests published `KILLED` with the same event, literal backend, authored identity and four ordinary test results. The helper change emitted `OBS helper=changed-helper` in all four stages. It changed the replay input hash and retained the same test inventory and behavior. The separate pre-fix inventory fell outside these timing samples. There was one observation per condition, with concurrent one-worker Gradle checks on the same host. These values describe those requests.

| Request | Wall s | Peak process-tree RSS KiB | RSS samples |
| --- | ---: | ---: | ---: |
| Clean | 154.540 | 1,355,760 | 881 |
| Warm, unchanged | 113.981 | 1,529,952 | 685 |
| Warm, changed test helper | 147.557 | 1,567,264 | 871 |

The first clean requests in the integrated build table describe different project or toolchain workloads. The first Spring request had no valid RSS sample. The earlier clean 2.4.21 retry had 832 positive RSS samples and also shared the host with other Gradle work.

The first fresh evidence archive `komust-issue-118-qualification-evidence.zip` has SHA-256 `1350ac476ab8af9acae7e7ffa3487f8904dc355cf1ceb1c304721d3a4ce467e7`. The coroutines retry archive `komust-issue-118-qualification-retry-evidence.zip` has SHA-256 `3d4adb4f971a9d3f7ce6327cfe28b77d59641bb489757a44648bc9030823eac3`. The repeat series and subsequent inventory attempts are in `komust-issue-118-qualification-cost-and-compatibility.zip` with SHA-256 `e18a05a72ec08cf86b6dfb0830fbefb943d27dd6785933c0b83a9c2b4081db02`. The archives preserve the available raw Gradle logs, ordinary XML, replay reports, test roots, authored catalogs and mutation manifests. The two later archives also identify the staged binary hashes.

## Historical scoped cost

One sample per clean/warm cell, 18 in total. Each invocation used one worker and a single-use Gradle JVM with Kotlin compilation in process, on arm64 macOS with 32 GiB RAM. It included the scoped original, literal, stock automatic, and direct-activation test tasks. The dependency artifacts had already been staged. Warm runs forced the ordinary test tasks. Gradle build cache and Komust result cache were disabled. Four ordinary tests per pass across the three projects ran in each of three ordinary modes, for 12 test-method executions. The automatic engine executed zero selected mutant tests. These timings compare requests with equivalent outcomes across historical compiler configurations. One observation per cell cannot establish a speedup.

| Project | Komust and Kotlin | Clean s / peak MiB | Warm s / peak MiB |
| --- | --- | ---: | ---: |
| Okio | `f683b7d`, 2.4.0 | 23.9 / 1,234 | 11.3 / 940 |
| Okio | `e161f6b`, 2.4.0 | 17.4 / 1,220 | 13.4 / 939 |
| Okio | `e161f6b` patched, 2.4.21 | 25.9 / 1,271 | 13.7 / 939 |
| Spring | `f683b7d`, 2.4.0 | 15.2 / 1,160 | 11.1 / 904 |
| Spring | `e161f6b`, 2.4.0 | 28.0 / 1,094 | 11.7 / 911 |
| Spring | `e161f6b` patched, 2.4.21 | 19.0 / 1,240 | 11.7 / 917 |
| coroutines | `f683b7d`, 2.4.0 | 22.9 / 1,162 | 11.5 / 925 |
| coroutines | `e161f6b`, 2.4.0 | 21.5 / 1,245 | 12.8 / 945 |
| coroutines | `e161f6b` patched, 2.4.21 | 30.0 / 1,267 | 13.0 / 945 |

One historical incremental request per cell covered all three projects, with Gradle's up-to-date checks enabled. Changed helpers kept the same test inventory and assertions. In the unchanged `f683b7d` and `e161f6b` runs, earlier clean retakes had changed XML output destinations on Spring and Okio, respectively, so some tasks ran. See exact arguments and XML in `performance.json`, `measure/` and `incremental/`.

| Komust and Kotlin | Unchanged s / peak MiB / ordinary test methods | Changed helper s / peak MiB / ordinary test methods |
| --- | ---: | ---: |
| `f683b7d`, 2.4.0 | 10.7 / 824 / 3 | 23.9 / 1,192 / 12 |
| `e161f6b`, 2.4.0 | 10.1 / 831 / 6 | 24.9 / 1,296 / 12 |
| `e161f6b` patched, 2.4.21 | 8.3 / 702 / 0 | 21.8 / 1,300 / 12 |

## Historical full upstream module controls

| Revision and task | Toolchain | Original passed / skipped | Literal observation | Literal time s / peak MiB |
| --- | --- | ---: | --- | ---: |
| Okio `4df5c8c`, `:okio:jvmTest` | Gradle 8.4, JDK 17 | 4,805 / 48 | 27 failures including `PathTest.relativeUnixDot[jvm]` | 304.5 / 1,395 |
| Spring `df81736`, `:spring-test:test` | Gradle 9.4, JDK 25 | 3,831 / 54 | One failing reified `ResponseSpec.expectBodyList` test | 121.6 / 2,097 |
| coroutines `0ea765f4a9e8d77867b9671f093651771c122277`, `:kotlinx-coroutines-core:jvmTest` | Gradle 8.13, Kotlin 2.2.0, JDK 11 test toolchain | 2,173 / 7 | `CatchTest.testCancellationFromUpstreamCatch[jvm]` failed before the full edited suite stopped | 417.5 to cutoff / 2,264.5 |

For Okio the original took 407.6 s at 1,392 MiB. For Spring it took 465.5 s at 2,455 MiB. Each original and edited run had the same total test inventory. One module-clean and one warm forced repeat of the identical literal preserved the same named failures for each project. Okio took 630.6 s / 1,784 MiB and 255.9 s / 1,127 MiB. Spring took 111.1 s / 2,831 MiB and 105.7 s / 1,809 MiB. The repeats cleaned only the target module, so dependency outputs could be reused. The archive includes unsuccessful Spring clean attempts separately.

At historical pin `997d2f2`, Gradle 4.10 could not resolve the retired Dokka plugin `0.9.16-rdev-2-mpp-hacks`. The separate runnable pin `0ea765f` changed `Flow.catchImpl` to use `currentCoroutineContext()`. The full-suite control changes the disjunction combining downstream-exception and cancellation checks to a conjunction. The original full run took 139 s. A focused invocation on the same ordinary task confirmed the cancellation test passed 1/1 on the original and failed 1/1 on the literal. A 417.5 s cutoff gives no full literal completion time or final failure count. Applying the historical Komust plugin to that multiplatform module registered a mutation task with no mutation compilation, manifests or test roots. The registration supplies no verified result.

The archived scripts and logs contain the exact flags. In their scratch tree, use `python3 native_retry.py okio --ci-jvm` and `python3 native_retry.py spring`, then `python3 native_literal.py okio` and `python3 native_literal.py spring`. The Okio control sets `-Dkjs=false -Dkwasm=false -Dknative=false -Dtest.java.version=17`. Use `python3 native_cost.py <project>` for the full module repeats. For coroutines, extract the runnable pin as documented in the archive, then use `python3 admit_jvm.py`, `python3 admit_literal.py` and `python3 confirm_cancellation.py`. The focused script runs `:kotlinx-coroutines-core:jvmTest --rerun --tests '*CatchTest.testCancellationFromUpstreamCatch*'` against both source states. Preserved evidence includes `native-summary.json` and the raw `ordinary/` XML and logs.

Every measured upstream literal with a completed focused observation was killed. Time to first verified survivor was unobserved. Full upstream integrated throughput was unmeasured.
