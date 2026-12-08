# Changelog

All notable user-visible changes to komust are recorded here. GitHub Release
notes reproduce the corresponding dated version section exactly.

## [Unreleased]

## [0.1.0] - 2026-12-08

### Added

- Release qualification for public documentation and release notes.
- Staged consumer checks on Gradle 8.14.8 and 9.9.3 with Kotlin 2.4.21 and
  2.5.0 on JDK 24 and on supported JDK 27 combinations.
- Verification that the signed Maven Central bundle contains the same
  publication bytes as the staged release candidate.

### Fixed

- Authored discovery on Kotlin 2.5.0, including omission of inherited default
  arguments.
- Running authored discovery and mutation testing together on Gradle.
- Changed-file scope when Git uses mnemonic diff prefixes.
- Worker exit reporting when a forced shutdown closes the process output pipe.
- Mutation runs in projects that enable Gradle's configuration cache.
- Verified replay in Gradle builds that use `buildSrc`.

