# Pinned JVM adaptations

These archived original adaptations and test witnesses are from Experiment 7. Each imported production file retains its upstream copyright and Apache License 2.0 notice. The Gradle runner checks their exact bytes against the archived SHA-256 values and checks that applying the frozen patch yields the archived literal SHA-256.

- Okio preserves the internal Path source and JVM facade from the pinned revision. The adaptation removes the Native-only annotation and adds a same-file JVM bridge. [Upstream source](https://github.com/square/okio/blob/4df5c8ceed5ff3a3491b71c44a3ae07560a11946/okio/src/commonMain/kotlin/okio/internal/Path.kt)
- Spring preserves the target inline overload in its original package. The adaptation adds a JVM entry point for the reified nullable list. [Upstream source](https://github.com/spring-projects/spring-framework/blob/df817364b2957f8bf0203f376d1333585e585e12/spring-test/src/main/kotlin/org/springframework/test/web/reactive/server/WebTestClientExtensions.kt)
- kotlinx.coroutines preserves the cancellation predicate and multifile class annotations. The adaptation adds a JVM entry point for the four cancellation controls. [Upstream source](https://github.com/Kotlin/kotlinx.coroutines/blob/997d2f231fa0a857579f1c370e930a9c1dedd8e5/kotlinx-coroutines-core/common/src/flow/operators/Errors.kt)
