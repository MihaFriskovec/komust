# Qualification manifest

`generateQualificationManifest` stages the complete public release candidate and
writes `build/qualification/qualification-manifest.json`. The schema-versioned
document identifies the candidate's full Git commit and fixed SemVer version,
then inventories the plugin marker and four implementation coordinates. Every
file in each coordinate/version directory is bound by filename, byte size, and
SHA-256.

Stage from a clean Git worktree with the candidate version committed. Staging
checks for tracked changes and untracked files before building the artifacts.
The manifest records the commit used for staging.

Run the verifier against the staged repository:

```shell
./gradlew verifyQualificationManifest
```

Keep the generated manifest at `build/qualification/qualification-manifest.json`.
To compare it with a downloaded production repository tree, pass the repository's
project-relative directory. Production verification reads the saved manifest and
requires it to exist.

```shell
./gradlew verifyQualificationManifest -PqualificationRepository=production-repository
```

Detached signatures and checksum sidecars (`.asc`, `.md5`, `.sha1`, `.sha256`,
and `.sha512`) are transport-derived and may be regenerated in production. They
are not candidate files. Adding, removing, renaming, resizing, or changing any
other staged file fails verification, including every JAR, POM, and Gradle module
metadata file.
