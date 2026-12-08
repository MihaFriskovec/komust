# Qualification manifest

`generateQualificationManifest` stages the complete public release candidate and
writes `build/qualification/qualification-manifest.json`. The schema-versioned
document identifies the candidate's full Git commit and fixed SemVer version,
then inventories the plugin marker and four implementation coordinates. Every
file in each coordinate/version directory is bound by filename, byte size, and
SHA-256.

Qualification requires a clean checkout of the fixed-version candidate commit.
The [consumer qualification workflow](../.github/workflows/qualify-consumer.yml)
stages the same publications for all six consumer builds. The final job emits
`qualified-release-<attempt>` after all six lanes pass. Configure required
reviewers on the `release-qualification` GitHub environment to approve the
candidate documentation. After a workflow failure, rerun all jobs so the
bundle contains evidence from a single attempt.

For 0.1.0, `komustPublicIdentity=github-fallback` selects Maven group
`io.github.mihafriskovec` and Gradle plugin ID
`io.github.mihafriskovec.komust`. The `.io` registry WHOIS returned
“Domain not found” for `komust.io` on 2026-12-08, and public DNS returned no
delegation for the domain. The GitHub-based coordinates use the repository
owner's GitHub account. Confirm that the release account controls the
namespace in Maven Central and can publish the plugin ID through the Gradle
Plugin Portal before uploading.

The `preferred` identity uses Maven group and Gradle plugin ID `io.komust`.
Changing the public identity requires updating the installation example in
`README.md` and qualifying the new commit from the beginning.

Run the verifier against the staged repository:

```shell
./gradlew verifyQualificationManifest
```

To compare the same manifest with a downloaded production repository tree, pass
its directory and the retained qualification manifest:

```shell
./gradlew verifyQualificationManifest \
  -PqualificationRepository=production-repository \
  -PqualificationManifest=release-evidence/qualification-manifest.json
```

Detached signatures and checksum sidecars (`.asc`, `.md5`, `.sha1`, `.sha256`,
and `.sha512`) are transport-derived and may be regenerated in production. They
are not candidate files. Adding, removing, renaming, resizing, or changing any
other staged file fails verification, including every JAR, POM, and Gradle module
metadata file.

The Central bundle verifier checks the three Central modules against the staged
manifest as well as verifying their detached signatures and checksums.

The qualification artifact also contains `distribution-sbom.json`, a
schema-validated CycloneDX 1.7 inventory tied to the candidate commit and
version. It resolves the published marker and the separate compiler and engine
classpaths from the staged repository. The SBOM checks the first-party artifact
hashes against this manifest and records the adapter's runtime relationships
to the compiler and engine.

After both registries make a candidate public, the isolated consumer accepts
`-PkomustPublicVerification=true` in place of its staged repository flag. Run
it with a fresh Gradle user home and the same candidate coordinates and
verification tasks as the qualification workflow. This mode resolves the
marker and adapter from the Gradle Plugin Portal and the three implementation
libraries from Maven Central.

## Import a candidate

Configure the GitHub `release-qualification` environment with a required
reviewer before pushing a fixed-version candidate. A push to
`release-candidate/VERSION` runs credential-free qualification for that commit.
The branch version must match `gradle.properties`. Once the workflow is on
the default branch, it can also be dispatched manually.

When approving `release-qualification`, copy the comment shown in the stage
summary. It has the form `Qualify RUN_ID/ATTEMPT`. Use the comment for the
attempt being reviewed, including when all jobs are rerun.

With the qualified commit checked out, use Python 3.11 or newer and an
authenticated GitHub CLI to import the successful run attempt. The state
directory must be outside the checkout.

```shell
./release --state-dir /path/to/komust-release import --run RUN_ID --attempt ATTEMPT
./release --state-dir /path/to/komust-release status
```

Import verifies GitHub's archive digest and attempt-specific approval, the candidate
version and commit, the staged repository, the Central bundle contents, and
the SBOM identity. It stores a local copy of the evidence with a checkpoint
that records the file digests.

To rehearse locally, unpack the qualification artifact and use a separate
state directory.

```shell
./release --state-dir /path/to/komust-rehearsal --dry-run import \
  --evidence /path/to/unpacked-qualification --attempt ATTEMPT
./release --state-dir /path/to/komust-rehearsal --dry-run advance upload-central
```

The rehearsal accepts one simulated action at a time. Follow with
`validate-central`, `promote-central`, `verify-central`, `submit-portal`, `check-portal`,
`verify-publication`, `prepare-release`, and `finalize`. Add `--pending` to
`validate-central`, `verify-central`, or `check-portal` to rehearse pending
review or propagation. The final
checkpoint is `Dry-run complete`.

## Prepare and validate the Central deployment

After live import, give the signing process the ASCII-armored private key
through `KOMUST_CENTRAL_SIGNING_KEY` and its passphrase through
`KOMUST_CENTRAL_SIGNING_PASSWORD`. Provide the matching ASCII-armored public
certificate as a file, using a distinct key from qualification.

```shell
./release --state-dir /path/to/komust-release prepare-central --public-key /path/to/release-public.asc
```

This creates a ZIP from the exact qualified files with production signatures
and checksums. The checkpoint records the ZIP's SHA-256 and signing
fingerprint. The signing process receives no Central token.

Use `MAVEN_CENTRAL_USERNAME` and `MAVEN_CENTRAL_PASSWORD` for the
separate upload and validation steps.

```shell
./release --state-dir /path/to/komust-release advance upload-central
./release --state-dir /path/to/komust-release advance validate-central
```

An ambiguous upload freezes further uploads. Look up the prepared ZIP's
deployment name in Central Portal, then run `reconcile-central --deployment
DEPLOYMENT_ID` to check and record that exact object. Validation in progress
can be checked again without sending the ZIP again. To drop a private
validated or failed deployment, use `abort-central --confirm "VERSION
DEPLOYMENT_ID"`.

If the drop response is lost, use `reconcile-abort` with the Central token.
It checks the recorded deployment ID and confirms that none of the candidate's
Central files are public before recording the abort. A deployment that still
appears private stays pending. If publication has started, continue with
`verify-central`. [Central Publisher API](https://central.sonatype.org/publish/publish-portal-api/#publish-or-drop-the-deployment)

## Promote and verify Central

Before promoting Central, run the Plugin Portal validation below for the same
qualified candidate.

Confirm both the version and deployment ID to promote the validated object.
The release command checks the exact deployment status and downloads every
private JAR, POM, and Gradle module file to compare it with the prepared bundle
before requesting publication. [Central private deployment downloads](https://central.sonatype.org/publish/publish-portal-api/#manually-testing-a-deployment-bundle)

```shell
./release --state-dir /path/to/komust-release promote-central --confirm "VERSION DEPLOYMENT_ID"
./release --state-dir /path/to/komust-release verify-central
```

If the promotion response is lost, use `reconcile-promotion` with the Central
token to read the recorded deployment's status. The command keeps a deployment
that still reports `VALIDATED` frozen until Central reports a publish outcome.

`verify-central` uses the public Maven Central repository without a publishing
token. The first public file consumes the version, even if the remaining files
are still propagating. Repeat public verification until every primary file
matches the qualified SHA-256. A public file with different bytes stops the
release as an incomplete publication.

Qualification uses nmcp 1.6.2. The release transport uses the JReleaser 1.27.0
Central SDK with retries disabled. In a loopback test, nmcp sent the ZIP again
after a server received it and replied with HTTP 503. The release transport
must preserve that outcome for reconciliation. [Staged Central deployments](https://jreleaser.org/guide/latest/reference/deploy/maven/maven-central.html#_staged_deployments)

## Validate and submit to the Gradle Plugin Portal

Set `GRADLE_PUBLISH_KEY` and `GRADLE_PUBLISH_SECRET` for the Portal account
that controls the selected plugin ID. Run validation as soon as the release
evidence has been imported.

```shell
./release --state-dir /path/to/komust-release validate-portal
```

The command runs Gradle's strict plugin validation and the authenticated
`publishPlugins --validate-only` check in an isolated Gradle user home. It
checks the staged marker's dependency and compares the adapter JAR, sources,
Javadoc, POM, and Gradle module metadata with the imported qualification bytes
before the Portal request. [Gradle Plugin Portal validation and account setup](https://docs.gradle.org/current/userguide/publishing_gradle_plugins.html)

Once `verify-central` has recorded all Central files as public, confirm the
exact `PLUGIN_ID:VERSION` to submit to the Portal.

```shell
./release --state-dir /path/to/komust-release submit-portal --confirm "PLUGIN_ID:VERSION"
./release --state-dir /path/to/komust-release check-portal
```

The Portal can hold a submitted version for review. Repeat `check-portal`
while review or propagation is pending, including when a submission response
was lost. The check uses public repository URLs without credentials. It verifies
the marker's same-version dependency and all five adapter file hashes. If
reconciliation requires a Portal support response, retain that response with
the release records. For a definitive rejection identifying this plugin and
version, save the notice locally and use the following command.

```shell
./release --state-dir /path/to/komust-release record-portal-rejection \
  --confirm "PLUGIN_ID:VERSION" --notice /path/to/portal-rejection.txt
```

The checkpoint stores the notice digest and records the release as incomplete.

## Verify the published distribution

After `check-portal` records the release as public, run verification with
JDK 24 and the public certificate used during Central signing.

```shell
./release --state-dir /path/to/komust-release verify-publication --public-key /path/to/release-public.asc
```

Verification downloads all 21 primary files from their public repositories.
It checks the POMs, module metadata, and archives against their qualified
digests and the Portal-generated marker against its verified public digest.
It checks the repositories' MD5 and SHA-1 sidecars and verifies any SHA-256
and SHA-512 sidecars they serve. Central signatures must match the signed
bundle and pass OpenPGP verification. The Plugin Portal marker and adapter are
published unsigned. [Central's checksum and signature requirements](https://central.sonatype.org/publish/requirements/immutability/)

A fresh Gradle user home resolves the plugin by ID, checks the marker's
same-version adapter dependency and the four resolved Komust JAR hashes,
runs the consumer tests and `mutationTest --all`, and validates the reports.
The checkpoint pins the resulting `publication-verification.json` by SHA-256.
A reported transient network failure keeps the step pending for retry.
A missing required artifact, integrity mismatch or substantive consumer failure
records an incomplete publication.

## Review and finalize on GitHub

Use an authenticated GitHub CLI with repository Contents write access and
support for `gh release verify` and `gh release verify-asset`. Enable
immutable releases in the repository before finalization.
[GitHub immutable releases](https://docs.github.com/en/code-security/concepts/supply-chain-security/immutable-releases)

```shell
./release --state-dir /path/to/komust-release prepare-release
```

Review the printed local directory. It contains the annotated tag target, the
changelog-derived notes, five package links, and four assets. The assets are the
qualification manifest, versioned CycloneDX SBOM, publication verification
report, and `SHA256SUMS`. Use the printed tag, full commit SHA, and review
SHA-256 as the confirmation.

```shell
./release --state-dir /path/to/komust-release finalize --confirm "TAG COMMIT REVIEW_SHA256"
./release --state-dir /path/to/komust-release reconcile-finalization
```

Each `finalize` call performs one write in order. It pushes the reviewed
annotated tag, creates a draft, uploads the four assets one at a time, and
publishes the draft. Reconcile after each write, even if its response was lost.
The checkpoint pins the tag object and draft ID. The final reconciliation
requires the immutable release, all four remote asset digests, and GitHub's
cryptographic attestations. [Verify a GitHub release and its assets](https://docs.github.com/en/code-security/how-tos/secure-your-supply-chain/secure-your-dependencies/verify-release-integrity)

For a consumed version with an incomplete publication, prepare and finalize
the same way. The review includes a visible **incomplete publication — do not
use** notice, the known results from each registry, and a failed verification
report. The finished release is a prerelease and cannot be promoted to a
successful Komust release.

## Credential custody

Keep the registry and signing credentials with the local release custodian.
Use a short-lived Central token for each release and revoke it when the
Central steps are complete. Rotate the Portal key annually and after any
suspected compromise. Review the signing key before it expires or if its
custody changes.

Before a second maintainer publishes, give each maintainer a separate GitHub
and registry identity. Configure the `release-qualification` environment so
the maintainer submitting a candidate cannot approve their own run. Record who
qualifies and who publishes the candidate.
