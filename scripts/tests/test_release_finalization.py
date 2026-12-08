import json
from pathlib import Path
import runpy
import tempfile
from types import SimpleNamespace
import unittest

from scripts import release_finalization as finalization


release = runpy.run_path(str(Path(__file__).resolve().parents[2] / "release"))


class FinalizationTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.directory = Path(scratch.name)
        self.checkpoint = self.directory / "checkpoint.json"
        self.candidate = {"version": "0.1.0", "commit": "a" * 40, "group": "io.komust", "pluginId": "io.komust"}
        self.state = {"state": "Publication Verified", "versionConsumed": True, "revision": 7,
                      "candidate": self.candidate, "origin": {"attempt": 1}, "evidence": "evidence"}
        stage = self.directory / "evidence/qualification-1-stage/build"
        qualification = stage / "qualification"
        qualification.mkdir(parents=True)
        coordinate = {"group": "io.komust", "artifact": "komust-engine", "version": "0.1.0",
                      "files": [{"name": "komust-engine-0.1.0.pom"}]}
        self.manifest = qualification / "qualification-manifest.json"
        self.manifest.write_text(json.dumps({"coordinates": [coordinate]}))
        (qualification / "distribution-sbom.json").write_text('{"bomFormat":"CycloneDX"}')
        notes = stage / "release"
        notes.mkdir()
        (notes / "notes.md").write_text("## [0.1.0] - 2026-12-08\n\n- Qualified changelog notes.\n")
        verification = self.directory / "verification.json"
        verification.write_text(json.dumps({"candidate": self.candidate, "outcome": "passed"}))
        self.state["publicationVerification"] = {"path": verification.name, "sha256": finalization.sha256(verification)}

    def prepare(self, state):
        return finalization.prepare(state, self.directory, release["save_checkpoint"], release["REPOSITORY"],
                                    release["CENTRAL_REPOSITORY"], release["PORTAL_REPOSITORY"])

    def test_consumed_failure_builds_a_distinct_review_with_four_unchanged_evidence_assets(self):
        state = {**self.state, "state": "Incomplete publication", "portalOutcome": "rejection recorded by custodian"}
        del state["publicationVerification"]
        prepared = self.prepare(state)
        directory, review = finalization.read_review(prepared, self.directory)
        self.assertTrue(review["prerelease"])
        self.assertEqual(review["makeLatest"], "false")
        self.assertIn("Incomplete publication — do not use", review["body"])
        self.assertIn("Qualified changelog notes", review["body"])
        self.assertEqual(set(review["assets"]), {"qualification-manifest.json", "komust-0.1.0-sbom.cdx.json",
                                                "publication-verification.json", "SHA256SUMS"})
        assets = directory / "assets"
        self.assertEqual(self.manifest.read_bytes(), (assets / self.manifest.name).read_bytes())
        report = json.loads((assets / "publication-verification.json").read_bytes())
        self.assertEqual(report["outcome"], "failed")
        self.assertEqual(report["failure"]["portalOutcome"], state["portalOutcome"])
        for line in (assets / "SHA256SUMS").read_text().splitlines():
            sha256, filename = line.split()
            self.assertEqual(sha256, review["assets"][filename]["sha256"])
        (assets / "SHA256SUMS").write_text("changed")
        with self.assertRaisesRegex(finalization.FinalizationError, "Reviewed asset changed"):
            finalization.read_review(prepared, self.directory)

    def test_attested_incomplete_release_has_its_own_terminal_state(self):
        state = {**self.state, "state": "Incomplete publication"}
        del state["publicationVerification"]
        prepared = {**self.prepare(state), "githubReleaseId": 15, "githubTagObject": "b" * 40,
                    "githubPending": {"step": "publish"}}
        _, review = finalization.read_review(prepared, self.directory)
        published = {"id": 15, "name": review["title"], "body": review["body"], "prerelease": True,
                     "draft": False, "immutable": True, "html_url": "https://github.com/",
                     "assets": [{"name": name, "size": file["size"], "state": "uploaded",
                                 "digest": "sha256:" + file["sha256"]} for name, file in review["assets"].items()]}
        remote = SimpleNamespace(
            tag=lambda name: {"ref": f"refs/tags/{name}", "object": {"type": "tag", "sha": "b" * 40}},
            releases_for=lambda name: [published],
            attestations_verified=lambda *_: True,
        )
        terminal = finalization.advance(prepared, self.checkpoint, None, remote, release["save_checkpoint"],
                                        reconcile=True)
        self.assertEqual(terminal["state"], "Incomplete publication finalized")
        self.assertTrue(terminal["versionConsumed"])
        with self.assertRaisesRegex(finalization.FinalizationError, "requires a consumed version"):
            self.prepare(terminal)

    def test_finalization_reconciles_writes_and_binds_terminal_state_to_attested_review(self):
        state = self.prepare(self.state)
        confirmation = f"v0.1.0 {self.candidate['commit']} {state['githubReview']['sha256']}"
        checkpoint = self.checkpoint
        save = release["save_checkpoint"]

        class MockGitHub:
            tag_ref = None
            release = None
            attestations_ready = False
            immutable = False
            calls = []

            def immutability(self):
                return self.immutable

            def tag(self, name):
                return self.tag_ref

            def releases_for(self, name):
                return [self.release] if self.release else []

            def annotated_object(self, tag, commit, message):
                return "b" * 40

            def push_tag(self, tag, object_id):
                self.calls.append("tag")
                self.tag_ref = {"ref": f"refs/tags/{tag}", "object": {"type": "tag", "sha": object_id}}
                raise finalization.FinalizationError("lost tag response")

            def create_draft(self, review):
                self.calls.append("draft")
                self.release = {"id": 13, "name": review["title"], "body": review["body"], "prerelease": False,
                                "draft": True, "immutable": False, "assets": [], "html_url": "https://github.com/"}

            def upload(self, release_id, file):
                self.calls.append("asset")
                self.release["assets"].append({"name": file.name, "size": file.stat().st_size,
                                               "state": "uploaded", "digest": "sha256:" + finalization.sha256(file)})

            def publish(self, release_id, review):
                self.calls.append("publish")
                self.release.update(draft=False, immutable=True)
                raise finalization.FinalizationError("lost publish response")

            def attestations_verified(self, tag, commit, release_id, assets):
                return self.attestations_ready

        remote = MockGitHub()
        save(checkpoint, state)

        def step(reconcile=False):
            current = json.loads(checkpoint.read_bytes())
            updated = finalization.advance(current, checkpoint, confirmation, remote, save, reconcile=reconcile)
            save(checkpoint, updated)
            return updated

        with self.assertRaisesRegex(finalization.FinalizationError, "Enable immutable"):
            step()
        self.assertEqual(remote.calls, [])
        remote.immutable = True
        with self.assertRaisesRegex(finalization.FinalizationError, "lost tag"):
            step()
        with self.assertRaisesRegex(finalization.FinalizationError, "Reconcile the pending"):
            step()
        self.assertFalse(step(reconcile=True)["pending"])
        self.assertEqual(step()["githubPending"]["step"], "draft")
        self.assertEqual(step(reconcile=True)["githubReleaseId"], 13)
        for _ in range(4):
            self.assertEqual(step()["githubPending"]["step"], "asset")
            self.assertFalse(step(reconcile=True)["pending"])
        with self.assertRaisesRegex(finalization.FinalizationError, "lost publish"):
            step()
        self.assertTrue(step(reconcile=True)["pending"])
        remote.attestations_ready = True
        remote.release["immutable"] = False
        with self.assertRaisesRegex(finalization.FinalizationError, "without the reviewed immutable payload"):
            step(reconcile=True)
        remote.release["immutable"] = True
        self.assertEqual(step(reconcile=True)["state"], "Public Release")
        self.assertEqual(remote.calls, ["tag", "draft", "asset", "asset", "asset", "asset", "publish"])
        with self.assertRaisesRegex(finalization.FinalizationError, "Prepare the local release review"):
            step()
