# Kotlin/JVM mutation testing • implementer handoff

**Recommendation for the first experiment.** Take one multiplication in an ordinary Gradle module. Compile the literal Kotlin edit independently and compare it with the same edit activated by the existing Komust IR engine. First let a weak test miss the edit. Strengthen the test and replay it. Then try a zero divisor. That last input can distinguish two implementations that both get a kill.

**Decision this plan supports.** Choose the engine, or combination of engines, that reproduces the broadest set of meaningful changes to authored Kotlin/JVM behavior. Test Komust IR first. The eight catalog entries below are agreed candidates for qualification. Release coverage, compatible versions and performance are outcomes to measure. Expected results in this document are predictions from Kotlin semantics or cited code. The experiments have yet to run. [Architecture decision](https://github.com/MihaFriskovec/komust/issues/106#issuecomment-7259911907) · [Catalog decision](https://github.com/MihaFriskovec/komust/issues/105#issuecomment-7259834153)

## First experiment • from a surviving edit to a reproducible kill

1. **Set up the control.** Use isolated copies of a one-module Kotlin/JVM Gradle project with JUnit Jupiter. The repo's standalone `komust-example` provides a matching build configuration. For the smallest fixture, keep its build wiring and substitute the two files below for its sample sources and tests in the copies. Record the wrapper, Kotlin, JDK, test engine and revision. Use this checkout’s reproducibility pins for the first run: Kotlin 2.4.0, Gradle 9.7.1, JDK 21 and JUnit 6.1.3. From the repository root, its ordinary task is `./gradlew -p komust-example test --rerun-tasks --no-build-cache`. Check the test actually executed. No changed files or base ref are needed to select the module. [Example build](https://github.com/MihaFriskovec/komust/tree/158a2d150a2e0a42b95eafa46e9a0d8e263d5258/komust-example)

   `src/main/kotlin/example/Math.kt`

   ```kotlin
   package example

   fun mul(a: Int, b: Int): Int = a * b
   ```

   `src/test/kotlin/example/MathTest.kt`

   ```kotlin
   package example

   import org.junit.jupiter.api.Assertions.assertEquals
   import org.junit.jupiter.api.Assertions.assertTrue
   import org.junit.jupiter.api.Test

   class MathTest {
       @Test fun positiveProduct() {
           assertTrue(mul(7, 2) > 0)
       }
   }
   ```

2. **Run the weak suite four ways.** A is the uninstrumented original. B is the original with instrumentation and every switch off. C has exactly one hand edit, `a * b` → `a / b`, with ordinary compilation, no mutation instrumentation and the same test task. D uses the instrumented original with just its multiplication-to-division switch active. Compare A with B and C with D. In this fixture the weak test unconditionally calls the sole expression in `mul`; record the invocation and result as evidence of reach. The test passes with both 14 and 3. For the literal edit this is a **survivor**.
3. **Show the finding and replay.** The developer sees `example/Math.kt`, the span of `a * b`, its replacement `a / b`, the participating task and the passing test. Add `@Test fun exactProduct() { assertEquals(14, mul(7, 2)) }` inside `MathTest`. Repeat the healthy baseline and replay that exact edit. The new test should pass on A and B and reproducibly fail with actual value 3 on C and D. Keep the weak test. Report the killing test by name and identify this as a targeted replay. If the site or original text has changed and cannot be matched uniquely, explain that the replay target is stale.
4. **Challenge the apparent agreement.** Run a diagnostic witness on each build for `mul(7, 0)`, outside the suite used to decide the weak verdict. Capture return value or exception type. Original Kotlin returns 0. Literal division throws `ArithmeticException`. The existing IR behavior test expects the active switch to return 1. This is the positive control for detecting a bad implementation of an edit. A harness that declares agreement on that input is unfit to qualify the remaining catalog. [Existing operator behavior test](https://github.com/MihaFriskovec/komust/blob/e161f6b260e64aa3b43c3555a48971a80841540f/komust-compiler-plugin/src/test/kotlin/io/komust/compiler/OperatorBehaviourTest.kt#L50-L69)

| Expected observation | A • original | B • inactive IR required | C • literal edit | D • active IR, from inspected test |
| --- | --- | --- | --- | --- |
| Weak suite, input (7, 2) | Pass, 14 | Pass, 14 | Pass, 3 | Pass, 3 |
| Add exactProduct, same input | Both pass | Both pass | exactProduct fails, 3 | exactProduct fails, 3 |
| Separate witness, input (7, 0) | Returns 0 | Returns 0 | Throws ArithmeticException | Returns 1 |

**How to drive D today.** The legacy example exposes `./gradlew -p komust-example mutationTest --all` for a whole-module run. Match the arithmetic finding to the authored file, span and replacement, then use the existing compiler test harness to isolate it. The harness compiles the fixture, obtains the ID for `ARITH_TIMES_TO_DIV`, clears or activates its switch, and invokes the function. Capture the underlying exception when using reflection. For the experiment, supply the woven classes on the consumer test runtime classpath and activate the manifest ID in the same fork that runs the JUnit suite. Clear it for B. Log the loaded class origin, active ID and executed tests. The legacy --tests option selects tests, so it cannot identify the edit. A compiler-harness pass alone cannot certify the Gradle run. The replacement's public replay command and report format are open. [Legacy example](https://github.com/MihaFriskovec/komust/tree/158a2d150a2e0a42b95eafa46e9a0d8e263d5258/komust-example) · [Switch activation in the existing test](https://github.com/MihaFriskovec/komust/blob/e161f6b260e64aa3b43c3555a48971a80841540f/komust-compiler-plugin/src/test/kotlin/io/komust/compiler/OperatorBehaviourTest.kt#L31-L69)

**What to keep.** Save the source patch and span, test revision, test/task inventory, actual values, exceptions and event traces in all four builds, plus the named failure and repeat run. Keep the product verdict for each suite separate from the operator qualification result. If D returns 1 at zero, mark this implementation of the arithmetic edit unsupported until corrected or routed through a faithful backend. Other operators can proceed to comparison.

## What a developer can rely on

Start through Gradle for one Kotlin/JVM module. Print the selected production sources and ordinary JVM test tasks. Include integration or downstream tasks when configured. A root invocation may aggregate configured modules. Discover eligible source edits even where tests never execute. Leave production outputs and developer sources clean. Stop a broken or empty baseline with diagnostics. An interrupted campaign reports how much work finished and signals incomplete execution. A completed campaign prominently reports survivors and succeeds by default. Teams may opt into a quality gate. [Agreed workflow](https://github.com/MihaFriskovec/komust/issues/109#issuecomment-7259761925)

| Result | Minimum evidence |
| --- | --- |
| Killed | A named test passes on the original and reproducibly fails because the active edit changed its behavior. Record failure signature and task. |
| Survived | The specific expression ran and the declared suites, or a test selection already shown equivalent for this use, finished without detecting it. |
| Uncovered | Evidence establishes that no participating test reached this expression. |
| Invalid | Ordinary compilation of the literal edit fails against a healthy original. Record the compiler diagnostic. |
| Inconclusive | Unknown expression reach, flaky failure, missing test evidence, timeout or interruption. Record the reason and any partial results. |

A line hit can cover the left operand while the right operand never executes. Exercise both branches of a same-line short circuit to challenge any reach claim. **Skip** a site outside the operator definition, such as an ordinary user-defined method named `copy`. Mark an eligible, compilable edit **unsupported** when a backend cannot reproduce it. These are eligibility and implementation decisions. A survivor is evidence about this suite on this edit and does not establish a defect or semantic equivalence. [Qualification and verdicts](https://github.com/MihaFriskovec/komust/issues/105#issuecomment-7259834153)

## Behavior matrix

Freeze a manifest of eligible, independently compiled edits and witnesses before measuring any backend. The first eight rows form the agreed catalog. Throwing edits qualify for default use when the exception and preceding effects match Kotlin. The next eight are benchmark probes. A family may contain several fixtures. [Agreed catalog](https://github.com/MihaFriskovec/komust/issues/105#issuecomment-7259834153) · [Full benchmark matrix and controls](https://github.com/MihaFriskovec/komust/blob/ba65ac5e0b0b4e927f5b4b494ce336edc5c2b950/docs/research/kotlin-jvm-behavior-breadth.md)

| First catalog family | Authored edit | Observable difference or control |
| --- | --- | --- |
| Arithmetic | Int multiplication → division | Use (7, 2) and (7, 0). Add side-effecting operands and check order and count. |
| Ranges | `day in 1..limit` → `day in 1..<limit` | At day = limit = 3, true becomes false. Check an empty range too. |
| Short-circuit logic | Replace `&&` with logical OR in `allowed() && record()` | Both calls return false. The Boolean stays false, while calls to record rise from zero to one. |
| Null fallback | `readId() ?: defaultId()` → `defaultId()` | With a saved ID, check its value and trace. The edit calls only the fallback, once. |
| Safe cast | `value as? String` → `value as String` | Integer 42 produces null on the original and ClassCastException on the edit. |
| Exhaustive decisions | `Pending -> RETRY` → `Pending -> STOP` | Run each sealed state. Only Pending changes its result. |
| Default arguments | `retry(attempts = 1)` → `retry()` | With a default of 3 and all attempts failing, count one versus three. Also test a call that selects a different overload. |
| Data-class update | `order.copy(paid = true)` → `order.copy()` | An unpaid order stays unpaid in the edited copy. Compare all other fields and reject a same-named ordinary method. |

| Additional benchmark family | Authored edit | Witness |
| --- | --- | --- |
| Equality | `a == b` → `a === b` | Distinct equal data-class instances change true to false. |
| Overloaded operators | `cost + fee` → `cost - fee` | Record the domain method called, argument and result. Include a type with no minus. |
| Labeled control flow | `break@outer` → `break` | Nested-loop trace shows an extra outer iteration. |
| Cross-module inline declarations | Public inline predicate `n >= min` → `n > min` | Both downstream callers change together at equality. Count one authored edit. |
| Properties and delegation | Missing-key default 1 → 0 in a delegate's getValue | Present and absent keys distinguish the edit. Attribute it to the authored expression. |
| Collections and sequences | `take(2)` → `take(1)` before toList | Record elements and upstream calls. An unconsumed sequence does no upstream work. |
| Suspension and cancellation | Delete a user-written ensureActive() | Cancel at a controlled point before a write. Record whether the write occurs and the terminal cause. |
| Java interoperation | `javaValue()?.length ?: -1` → `javaValue()!!.length` | Null changes a return to a throw. Non-null input preserves length. Count one Java call. |

## Architecture and experiment order

Finding an expression, producing its replacement and activating one edit are separate jobs. Source syntax identifies the written span. Type information distinguishes the data-class operation from a lookalike. Kotlin's frontend selects overloads and checks types. Its intermediate representation (IR) lets Komust change what happens at runtime after those choices are made. JVM bytecode is later still, when one authored inline body can have several compiled copies. A backend earns credit for each edit it can express, activate across the whole program, and attribute back to the author. [Compiler-surface research](https://github.com/MihaFriskovec/komust/blob/036c1d5cdd5e7a929e9f9f95819e4a1ea1c274e9/docs/research/kotlin-jvm-mutation-surfaces.md)

| Candidate | What the implementer would reuse | Discriminating trade-off |
| --- | --- | --- |
| Existing Komust IR, first candidate | Dedicated mutation compilation, operators, runtime switch and worker pool. MutFlow also demonstrates Kotlin IR batching. | Amortizes compilation. An already-resolved call can preserve the wrong callee after an edit. Verify inactive behavior, source attribution and all inline copies. |
| Guarded Kotlin source | Borrow Stryker4s' approach of compiling guarded alternatives together. Use source syntax and resolution information for discovery. | Kotlin resolves the edited expression during compilation. The added guard can itself change smart casts, inference or overload choice. Compare inactive and active traces. |
| Kotlin-aware PIT | Reuse JVM workers, scheduling and reporting. Inspect Kotlin extensions separately with configuration and access recorded. | A single class replacement may change only one compiled inline caller. Demand agreement between both callers in the same execution. |
| One source edit per build | Borrow cargo-mutants' isolated source-tree workflow. Apply one patch and let the consumer build and test it normally. | Recompiles affected consumers, providing the reference and a possible fallback or production path. Measure the full rebuild cost. |

Stryker4s supplies the build-native user workflow across these choices. Stryker.NET informs batching and rollback when one guarded change breaks compilation. MutFlow's test opt-in is a constraint to assess against ordinary existing tests. These are design precedents. Published tool figures cannot supply a Kotlin/JVM result on this workload. [Framework comparison and upstream sources](https://github.com/MihaFriskovec/komust/blob/f0581057eb3d1ecbbe280d833b332a52b9d2160f/docs/research/mutation-testing-framework-design.md)

| Order and question | Fixture and baseline | Observation and decision |
| --- | --- | --- |
| 1 • Can the comparison expose an incorrect edit? | Arithmetic walkthrough above. Four builds, weak then strong suite, zero-divisor witness. | Require the expected mismatch to be detectable, the inactive run to match, and the stronger test to kill the literal edit. Fix the comparison if it misses the discrepancy. Withhold the affected IR operator on disagreement. |
| 2 • Can Kotlin choose a different call? | Two declarations: retry(attempts: Int = 3) and retry(). Give each a distinct recorded effect. Compare the explicit named call with the ordinary build after dropping the argument. Separately exercise the single-overload default-of-3 fixture. | Record the chosen callee, values and trace. Try guarded source and a literal-edit fallback on this same case if IR keeps the old target. Reject a guard if its inactive form changes resolution. |
| 3 • Can one declaration change every caller? | Two separately compiled modules call the same public inline predicate at the boundary. Rebuild both for the literal edit. Add a test comparing the callers and another asserting their original answer. | Original: both true. Edit: both false. Equality still passes, the original-answer test fails. Changing a single copy breaks equality and disqualifies that backend for the declaration. Count one finding at the declaration. Evaluate PIT and alternate source paths on the same fixture. |
| 4 • Which Kotlin edits qualify? | Complete the eight candidate rows and all 16 benchmark families. Add an invalid smart-cast rewrite, equivalent or discarded result, generated lookalike, same-line nested sites and same-named files. | Compare ordinary source validity, value or exception, ordered effects, source span, tests and reach per edit. Record rejected sites and duplicate findings separately. Select qualified operators individually or route a failing one to an alternative. |
| 5 • Does test execution reproduce the consumer? | Ordinary full Gradle tasks with Java/Kotlin tests, tags, custom integration task, resource and test JVM property. Add a disabled or aborted leaf, failing lifecycle hook, dynamic tests and same-line short circuit. | Compare executed tests/containers, outcomes, failure signatures and expression reach against the same full tasks with the literal edit. Keep full tasks when selection misses a killer. Emit inconclusive for unknown reach. |
| 6 • Which shortcuts are safe? | Fresh JVM, full suites, cache off as controls. Reorder pooled runs around mutable singleton and process state, inject a timeout, then add a killer or change a transitive test helper/resource with a warm cache. | Randomize order and record seed. Compare isolation, selected tests and warm outcomes independently. A reproducible false kill, false survivor or stale hit disqualifies that shortcut for the case. Fall back to fresh/full/cold execution as applicable. |
| 7 • Which versions and costs can we sustain? | Repeat pinned fixtures on both repo snapshots and one candidate compiler upgrade. Record plugin load, source rebuild, adapter changes, source offsets and semantic drift. Sample JVM changes in Okio, Spring and kotlinx.coroutines with green ordinary suites and pinned revisions. | Publish per-version faithful coverage, compiler maintenance changes, clean/warm time to first verified survivor and to completion, peak memory, test invocations and fallback rate. Use comparable results to choose version support, integrations and execution paths. |

**Run controls.** Hold the project revision, sources outside the one edit, test inventory for each suite revision, wrapper, compiler flags, JDK, resources and JVM options fixed across candidates. Record module paths, classpath and executed test IDs. Force fresh reference tasks and clean dependent outputs for inline edits. Run original → edit → original, repeat failures in a fresh process, and vary order across candidates with recorded seeds. If even the reference is unstable, retain the evidence as inconclusive. For cost, distinguish clean, warmed, unchanged rerun and rerun after a test-helper change. Report sample counts and paired timings. [Verdict experiments](https://github.com/MihaFriskovec/komust/blob/822b084de0ee39b4bfcbad92f72f47b7a9721070/docs/research/kotlin-jvm-verdict-evidence.md)

**Scoring and changing course.** For each of 16 families, report eligible edits faithfully reproduced, correctly located and correctly judged divided by frozen eligible reference edits. Count generated copies once. Retain unsupported and inconclusive eligible edits in the denominator. Show an empty family as having no eligible examples. Report false kills, false survivors, invalid edits, reason for each unsupported case, and the family's raw numerator and denominator. Compare real projects separately from planted gaps. For real-project scope, pin the change, source anchors and test task before running the tools. Use the same review budget and ask whether a developer can explain the edit and name a distinguishing test. A changed-code comparison is one benchmark alongside the whole-module run. [Benchmark design](https://github.com/MihaFriskovec/komust/blob/ba65ac5e0b0b4e927f5b4b494ce336edc5c2b950/docs/research/kotlin-jvm-behavior-breadth.md)

A reproducible semantic mismatch removes the affected capability from the candidate's score. Repeated failures on renewed overload resolution or cross-module edits trigger a comparison on those same fixtures. Prefer the backend or combination with the broadest verified Kotlin behavior. Use runtime and maintenance cost to choose among comparable candidates. Exact replay syntax, report serialization, release support and numerical performance targets remain open until there is evidence to choose them. [Architecture decision](https://github.com/MihaFriskovec/komust/issues/106#issuecomment-7259911907)

## Baselines used for this handoff

Published main was `e161f6b260e64aa3b43c3555a48971a80841540f`. The inspected checkout was `f683b7d088959574320d2c7df3606dcb91a31f43`. Their production compiler and engine sources agree. Main also contains a staged isolated-consumer build that can supply an independent packaging control. In the shared arithmetic IR implementation the zero check evaluates the divisor first and can skip the dividend. Add logging operands to distinguish exception fidelity from evaluation-order fidelity. These are code-inspection findings. No timing, compatibility range or new execution result follows from them. [Main consumer fixture](https://github.com/MihaFriskovec/komust/tree/e161f6b260e64aa3b43c3555a48971a80841540f/qualification/isolated-consumer) · [Arithmetic guard](https://github.com/MihaFriskovec/komust/blob/e161f6b260e64aa3b43c3555a48971a80841540f/komust-compiler-plugin/src/main/kotlin/io/komust/compiler/ir/KotlinIrCompat.kt#L445-L475) · [Original design](https://github.com/MihaFriskovec/komust/issues/1)
