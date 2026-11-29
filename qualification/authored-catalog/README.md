# Authored Kotlin qualification matrix

`frozen.json` pins 17 edits in 16 behavior families. Each entry names the authored change, its source and the witnesses that distinguish the original and literal. Argument omission checks both overload sets. The eight product operators account for nine edits. Elvis fallback requires experimental opt-in. The remaining families are benchmark inputs selected explicitly.

Stage the Komust plugin locally, then run the matrix using the repository wrapper.

```sh
./gradlew :komust-scope:publishAllPublicationsToTestMavenRepository \
  :komust-compiler-plugin:publishAllPublicationsToTestMavenRepository \
  :komust-gradle-plugin:publishAllPublicationsToTestMavenRepository
python3 qualification/authored-catalog/run.py --evidence /tmp/komust-catalog-evidence
```

Add `--catalog-only` to exercise the nine product edits plus the identity and invalid-edit controls. Add `--offline` after preparing the fixture dependencies. The runner writes the discovered catalog and the Gradle output for each execution, including the original compiler diagnostics for the invalid controls. It uses a temporary fixture tree, applies one patch per edited Gradle build, and restores the original between builds. The inline fixture rebuilds both downstream callers through the normal `:lib:test` dependencies.

The test fixture defaults to asserting the original behavior. `-PqualificationLiteral=<key>` makes the matching strong witness assert the independently fixed literal behavior. With the property absent, the same tests can be used to measure ordinary mutation test failures. Weak witnesses use the `Weak` method suffix.

In a Kotlin/JVM consumer build with Komust applied, use `./gradlew mutationDiscover --all` to write `build/komust/authored-edits-main.json`. Discovery accepts the same `--since`, `--files`, and `--scope` selectors as mutation testing. The catalog records repository-relative paths and zero-based, end-exclusive UTF-16 offsets. A single match can be replayed with `./gradlew mutationReplay --edit <id> --test-task test`.
