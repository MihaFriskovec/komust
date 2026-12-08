import json
import hashlib
import io
import os
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import patch
import zipfile
from urllib.error import HTTPError


release = runpy.run_path(str(Path(__file__).resolve().parents[2] / "release"))


class ReleaseTest(unittest.TestCase):
    def test_promotion_verifies_private_bytes_and_freezes_after_ambiguous_write(self):
        promote = release["promote_central"]
        reconcile = release["reconcile_promotion"]
        deployment = "9f47aa82-af0f-49ac-89a5-9d8a53bf9f2d"
        state = {
            "mode": "live", "state": "Central Validated", "revision": 4,
            "candidate": {"version": "0.1.0", "commit": "a" * 40, "group": "io.komust", "pluginId": "io.komust"},
            "portalValidated": "io.komust:0.1.0",
            "centralBundle": {"file": "qualified-central.zip"}, "centralDeployment": deployment,
        }
        confirmation = "0.1.0 " + deployment
        response = {"deploymentId": deployment, "deploymentName": state["centralBundle"]["file"],
                    "deploymentState": "VALIDATED",
                    "purls": [f"pkg:maven/io.komust/{artifact}@0.1.0" for artifact in release["CENTRAL"]]}
        calls = []
        verified = 14
        with tempfile.TemporaryDirectory() as scratch:
            checkpoint = Path(scratch) / "checkpoint.json"
            release["save_checkpoint"](checkpoint, state)

            def transport(action, *args):
                calls.append((action, *args))
                if action == "status":
                    return response
                if action == "verify-private":
                    self.assertEqual(args, (deployment, checkpoint.parent / state["centralBundle"]["file"]))
                    return {"verified": verified}
                self.assertEqual(action, "promote")
                self.assertEqual(args, (deployment,))
                self.assertTrue(json.loads(checkpoint.read_bytes())["centralPromotionPending"])
                raise release["ReleaseError"]("Timeout after promotion")

            with patch.dict(promote.__globals__, {"central_transport": lambda: transport,
                                                  "require_unpublished_central": lambda *_: None}):
                with self.assertRaisesRegex(release["ReleaseError"], "Confirm"):
                    promote(state, checkpoint, "wrong")
                with self.assertRaisesRegex(release["ReleaseError"], "Validate the candidate"):
                    promote({**state, "portalValidated": None}, checkpoint, confirmation)
                self.assertEqual(calls, [])
                with self.assertRaisesRegex(release["ReleaseError"], "every qualified private"):
                    promote(state, checkpoint, confirmation)
                self.assertEqual(json.loads(checkpoint.read_bytes()), state)
                verified = 15
                with self.assertRaisesRegex(release["ReleaseError"], "Timeout"):
                    promote(state, checkpoint, confirmation)
                frozen = json.loads(checkpoint.read_bytes())
                with self.assertRaisesRegex(release["ReleaseError"], "unresolved writes"):
                    promote(frozen, checkpoint, confirmation)
                with self.assertRaisesRegex(release["ReleaseError"], "pending Central promotion"):
                    release["advance_central"](frozen, "abort-central", checkpoint)
                self.assertEqual([call[0] for call in calls].count("promote"), 1)
                self.assertTrue(reconcile(frozen)["centralPromotionPending"])
                response["deploymentState"] = "PUBLISHING"
                recovered = reconcile(frozen)
                self.assertEqual(recovered["state"], "Central Publishing")
                self.assertFalse(recovered["centralPromotionPending"])

    def test_portal_reconciles_ambiguous_submission_and_requires_qualified_public_files(self):
        submit, check = release["submit_portal"], release["check_portal"]
        candidate = {"version": "0.1.0", "commit": "a" * 40, "group": "io.komust", "pluginId": "io.komust"}
        identity = "io.komust:0.1.0"
        marker, adapter = release["portal_paths"](candidate)
        pom = b"""<project xmlns="http://maven.apache.org/POM/4.0.0">
          <groupId>io.komust</groupId><artifactId>io.komust.gradle.plugin</artifactId>
          <version>0.1.0</version><packaging>pom</packaging>
          <dependencies><dependency><groupId>io.komust</groupId><artifactId>komust-gradle-plugin</artifactId>
          <version>0.1.0</version></dependency></dependencies></project>"""
        files = {f"komust-gradle-plugin-0.1.0{suffix}": suffix.encode()
                 for suffix in (".jar", ".pom", ".module", "-sources.jar", "-javadoc.jar")}
        hashes = {name: hashlib.sha256(content).hexdigest() for name, content in files.items()}
        state = {"mode": "live", "state": "Central Published", "versionConsumed": True, "revision": 8,
                 "candidate": candidate, "portalValidated": identity}
        downloads = {}
        submissions = []

        def read(path):
            if path in downloads:
                return {"url": path}, downloads[path]
            return {"url": path, "status": "missing"}, None

        with tempfile.TemporaryDirectory() as scratch:
            checkpoint = Path(scratch) / "checkpoint.json"
            release["save_checkpoint"](checkpoint, state)

            def transport(validate):
                submissions.append(validate)
                self.assertEqual(json.loads(checkpoint.read_bytes())["portalOutcome"], "ambiguous")
                return False

            with patch.dict(submit.__globals__, {
                "read_portal_file": read, "qualified_portal": lambda *_: (None, hashes),
                "portal_transport": lambda *_: transport,
            }):
                for wrong, confirmation, message in (
                    ({**state, "state": "Central Publishing"}, identity, "public Central"),
                    ({**state, "portalValidated": None}, identity, "Validate this candidate"),
                    (state, "0.1.0", "Confirm"),
                ):
                    with self.assertRaisesRegex(release["ReleaseError"], message):
                        submit(wrong, checkpoint, confirmation)
                downloads[marker] = pom
                with self.assertRaisesRegex(release["ReleaseError"], "marker is unpublished"):
                    submit(state, checkpoint, identity)
                downloads.clear()
                self.assertEqual(json.loads(checkpoint.read_bytes()), state)
                with self.assertRaisesRegex(release["ReleaseError"], "ambiguous"):
                    submit(state, checkpoint, identity)
                pending = json.loads(checkpoint.read_bytes())
                with self.assertRaisesRegex(release["ReleaseError"], "public Central"):
                    submit(pending, checkpoint, identity)
                self.assertEqual(submissions, [False])
                self.assertTrue(check(pending, checkpoint)["pending"])
                downloads[marker] = pom
                partial = check(pending, checkpoint)
                self.assertTrue(partial["pending"])
                self.assertEqual(partial["portalPublicFiles"][marker]["status"], "verified")
                notice = Path(scratch) / "portal-notice.txt"
                notice.write_text("Plugin io.komust version 0.1.0 was rejected")
                rejected = release["reject_portal"](partial, checkpoint, identity, notice)
                self.assertEqual(rejected["state"], "Incomplete publication")
                self.assertEqual(rejected["portalRejectionSha256"], release["digest"](notice))
                downloads.update({f"{adapter}/{name}": content for name, content in files.items()})
                published = check(partial, checkpoint)
                self.assertEqual(published["state"], "Plugin Portal Public")
                self.assertEqual(published["portalOutcome"], "public")
                self.assertEqual(len(published["portalPublicFiles"]), 6)
                downloads[marker] = pom.replace(b"<version>0.1.0</version></dependency>",
                                               b"<version>0.1.1</version></dependency>")
                self.assertEqual(check(partial, checkpoint)["state"], "Incomplete publication")

    def test_portal_transport_isolates_credentials_and_passes_only_qualified_files(self):
        transport = release["portal_transport"]
        env = {"GRADLE_PUBLISH_KEY": "portal-key", "GRADLE_PUBLISH_SECRET": "portal-secret",
               "MAVEN_CENTRAL_PASSWORD": "central-secret", "KOMUST_CENTRAL_SIGNING_KEY": "signing-key",
               "GH_TOKEN": "github-token", "GRADLE_PORTAL_URL": "https://example.invalid"}
        with tempfile.TemporaryDirectory() as scratch, patch.dict(os.environ, env, clear=True):
            directory = Path(scratch)
            (directory / "qualified.jar").write_bytes(b"qualified")

            def run(args, **kwargs):
                child = kwargs["env"]
                self.assertEqual(child["GRADLE_PUBLISH_KEY"], "portal-key")
                self.assertEqual(child["GRADLE_PUBLISH_SECRET"], "portal-secret")
                self.assertEqual(child.keys() & env.keys(), {"GRADLE_PUBLISH_KEY", "GRADLE_PUBLISH_SECRET"})
                self.assertIn("--validate-only", args)
                self.assertNotIn("portal-secret", " ".join(map(str, args)))
                files = Path(next(arg.split("=", 1)[1] for arg in args
                                  if str(arg).startswith("-PkomustQualifiedPortalFiles=")))
                self.assertEqual(list(files.iterdir()), [files / "qualified.jar"])
                self.assertEqual((files / "qualified.jar").read_bytes(), b"qualified")
                return type("Response", (), {"returncode": 0})()

            files = {"qualified.jar": release["digest"](directory / "qualified.jar")}
            with patch.object(transport.__globals__["subprocess"], "run", side_effect=run):
                self.assertTrue(transport(directory, files, directory)(True))
            self.assertEqual(list(directory.iterdir()), [directory / "qualified.jar"])

    def test_public_integrity_distinguishes_unavailable_missing_and_changed_sidecars(self):
        verify = release["verify_registry_file"]
        path, primary, signature = "group/artifact.jar", b"qualified", b"production signature"
        expected = hashlib.sha256(primary).hexdigest()
        data = {path: primary, path + ".asc": signature,
                **{path + suffix: hashlib.new(name, primary, usedforsecurity=False).hexdigest().encode()
                   for suffix, name in release["CHECKSUMS"].items()}}
        unavailable = set()

        def read(name, *, portal):
            if name in unavailable:
                return {"url": name, "status": "unavailable", "httpStatus": 503}, None
            if name not in data:
                return {"url": name, "status": "missing", "httpStatus": 404}, None
            return {"url": name}, data[name]

        with patch.dict(verify.__globals__, {"read_public_file": read}):
            def check(portal=False, valid=True):
                return verify(path, expected, portal=portal, signature=None if portal else signature,
                              verify_signature=lambda *_: valid)

            self.assertEqual(check()["signature"]["status"], "verified")
            self.assertEqual(check(valid=False)["status"], "mismatch")
            unavailable.add(path + ".sha1")
            self.assertEqual(check()["status"], "unavailable")
            unavailable.clear()
            del data[path + ".asc"]
            self.assertEqual(check()["status"], "mismatch")
            self.assertEqual(check(portal=True)["signature"]["status"], "not published")
            del data[path + ".sha512"]
            self.assertEqual(check(portal=True)["checksums"]["sha512"]["status"], "not published")
            data[path + ".sha1"] = b"wrong-hash"
            self.assertEqual(check(portal=True)["status"], "mismatch")

    def test_public_propagation_consumes_version_before_all_files_are_visible(self):
        class PublicFile(io.BytesIO):
            status = 200

            def __init__(self, url, data):
                super().__init__(data)
                self.url = url

            def geturl(self):
                return self.url

        with tempfile.TemporaryDirectory() as scratch:
            checkpoint = Path(scratch) / "checkpoint.json"
            state = {"state": "Central Publishing", "revision": 5,
                     "centralBundle": {"file": "qualified-central.zip"}}
            paths = {f"io/komust/{artifact}/0.1.0/{artifact}-0.1.0.pom": artifact.encode()
                     for artifact in sorted(release["CENTRAL"])}
            with zipfile.ZipFile(checkpoint.parent / state["centralBundle"]["file"], "w") as archive:
                for path, data in paths.items():
                    archive.writestr(path, data)
            visible = dict([next(iter(paths.items()))])

            def public(request, *, timeout):
                url = request if isinstance(request, str) else request.full_url
                path = url.removeprefix(release["CENTRAL_REPOSITORY"] + "/")
                if path not in visible:
                    raise HTTPError(url, 404, "not yet", {}, None)
                if not isinstance(request, str):
                    self.assertEqual(request.get_method(), "HEAD")
                return PublicFile(url, visible[path])

            verify = release["verify_public_central"]
            with patch.dict(verify.__globals__, {"urlopen": public}):
                first = verify(state, checkpoint)
                self.assertTrue(json.loads(checkpoint.read_bytes())["versionConsumed"])
                self.assertEqual(first["state"], "Central Publishing")
                self.assertTrue(first["pending"])
                with self.assertRaisesRegex(release["ReleaseError"], "already public"):
                    release["require_unpublished_central"](state, checkpoint)
                self.assertEqual(json.loads(checkpoint.read_bytes())["state"], "Version already public")
                visible.update(paths)
                last = verify(first, checkpoint)
                self.assertEqual(last["state"], "Central Published")
                self.assertEqual(len(last["centralPublicFiles"]), len(paths))
                self.assertTrue(last["versionConsumed"])
                visible[next(iter(paths))] = b"different publication"
                self.assertEqual(verify(first, checkpoint)["state"], "Incomplete publication")

    def test_central_token_is_scoped_to_transport_execution(self):
        create = release["central_transport"]
        keys = {
            "PATH": "/bin", "MAVEN_CENTRAL_USERNAME": "username-canary",
            "MAVEN_CENTRAL_PASSWORD": "token-canary", "GRADLE_PUBLISH_SECRET": "portal-canary",
            "KOMUST_CENTRAL_SIGNING_KEY": "signing-canary",
        }
        calls = []

        def invocation(args, **kwargs):
            calls.append((args, kwargs["env"]))
            return release["subprocess"].CompletedProcess(args, 0, stdout=b'{"deploymentId":"test"}')

        with patch.dict(os.environ, keys, clear=True), patch.object(release["subprocess"], "run", invocation):
            create()("upload", "central.zip")
        self.assertEqual(len(calls), 2)
        self.assertEqual(calls[0][1], {"PATH": "/bin"})
        self.assertEqual(calls[1][1], {key: keys[key] for key in ("PATH", "MAVEN_CENTRAL_USERNAME", "MAVEN_CENTRAL_PASSWORD")})
        for args, _ in calls:
            self.assertNotIn("canary", " ".join(map(str, args)))

    def test_abort_requires_exact_confirmation_and_a_fresh_private_status(self):
        advance = release["advance_central"]
        deployment = "9f47aa82-af0f-49ac-89a5-9d8a53bf9f2d"
        state = {
            "mode": "live", "state": "Central Validation Failed", "revision": 4,
            "candidate": {"version": "0.1.0", "commit": "a" * 40},
            "centralBundle": {"file": "qualified-central.zip"}, "centralDeployment": deployment,
        }
        with tempfile.TemporaryDirectory() as scratch:
            checkpoint = Path(scratch) / "checkpoint.json"
            release["save_checkpoint"](checkpoint, state)
            calls = []

            def transport(action, argument):
                calls.append((action, argument))
                if action == "status":
                    return {"deploymentId": deployment, "deploymentName": state["centralBundle"]["file"],
                            "deploymentState": "FAILED", "purls": []}
                self.assertTrue(json.loads(checkpoint.read_bytes())["centralAbortPending"])
                return {"dropped": True}

            with patch.dict(advance.__globals__, {"central_transport": lambda: transport}):
                with self.assertRaisesRegex(release["ReleaseError"], "Confirm"):
                    advance(state, "abort-central", checkpoint, confirmation="wrong")
                self.assertEqual(calls, [])
                result = advance(state, "abort-central", checkpoint, confirmation=f"0.1.0 {deployment}")
                self.assertEqual(calls, [("status", deployment), ("drop", deployment)])
                self.assertEqual(result["state"], "Central Aborted")
                self.assertEqual(result["revision"], 5)

    def test_lost_abort_response_reconciles_without_resending_delete(self):
        advance, reconcile = release["advance_central"], release["reconcile_abort"]
        deployment = "9f47aa82-af0f-49ac-89a5-9d8a53bf9f2d"
        candidate = {"version": "0.1.0", "commit": "a" * 40, "group": "io.komust"}
        state = {"mode": "live", "state": "Central Validation Failed", "revision": 4,
                 "candidate": candidate, "centralBundle": {"file": "qualified-central.zip"},
                 "centralDeployment": deployment}
        status = {"deploymentId": deployment, "deploymentName": state["centralBundle"]["file"],
                  "deploymentState": "FAILED"}
        confirmation = f"0.1.0 {deployment}"
        writes = []
        public_checks = []

        with tempfile.TemporaryDirectory() as scratch:
            checkpoint = Path(scratch) / "checkpoint.json"

            def transport(action, argument):
                self.assertEqual(argument, deployment)
                if action == "status":
                    return status
                self.assertEqual(action, "drop")
                self.assertTrue(json.loads(checkpoint.read_bytes())["centralAbortPending"])
                writes.append(argument)
                raise release["ReleaseError"]("Lost delete response")

            with patch.dict(advance.__globals__, {
                "central_transport": lambda: transport,
                "require_unpublished_central": lambda *args: public_checks.append(args),
            }):
                with self.assertRaisesRegex(release["ReleaseError"], "Lost delete response"):
                    advance(state, "abort-central", checkpoint, confirmation=confirmation)
                frozen = json.loads(checkpoint.read_bytes())
                with self.assertRaisesRegex(release["ReleaseError"], "reconcile-abort"):
                    advance(frozen, "abort-central", checkpoint, confirmation=confirmation)
                self.assertTrue(reconcile(frozen, checkpoint)["pending"])
                self.assertEqual(public_checks, [])
                status = {**status, "deploymentState": "PUBLISHING",
                          "purls": [f"pkg:maven/io.komust/{artifact}@0.1.0" for artifact in release["CENTRAL"]]}
                publishing = reconcile(frozen, checkpoint)
                self.assertEqual(publishing["state"], "Central Publishing")
                self.assertFalse(publishing["centralAbortPending"])
                status = {"deploymentId": "different", "notFound": True}
                with self.assertRaisesRegex(release["ReleaseError"], "could not find"):
                    reconcile(frozen, checkpoint)
                status = {"deploymentId": deployment, "notFound": True}
                aborted = reconcile(frozen, checkpoint)
                self.assertEqual(aborted["state"], "Central Aborted")
                self.assertFalse(aborted["centralAbortPending"])
                self.assertFalse(aborted["pending"])
                self.assertEqual(public_checks, [(frozen, checkpoint)])
                self.assertEqual(writes, [deployment])

    def test_ambiguous_upload_is_recorded_before_network_and_cannot_be_retried(self):
        advance = release["advance_central"]
        deployment = "9f47aa82-af0f-49ac-89a5-9d8a53bf9f2d"
        state = {
            "mode": "live", "state": "Qualified Candidate", "revision": 2,
            "candidate": {"version": "0.1.0", "commit": "a" * 40, "group": "io.komust"},
            "centralBundle": {"file": "qualified-central.zip"},
        }
        with tempfile.TemporaryDirectory() as scratch:
            checkpoint = Path(scratch) / "checkpoint.json"
            release["save_checkpoint"](checkpoint, state)

            def lost_response(action, argument):
                self.assertEqual(action, "upload")
                self.assertEqual(argument, checkpoint.parent / state["centralBundle"]["file"])
                frozen = json.loads(checkpoint.read_bytes())
                self.assertEqual(frozen["revision"], 3)
                self.assertTrue(frozen["centralUploadPending"])
                raise release["ReleaseError"]("Timeout after upload")

            with patch.dict(advance.__globals__, {"central_transport": lambda: lost_response,
                                                  "require_unpublished_central": lambda *_: None}):
                with self.assertRaisesRegex(release["ReleaseError"], "Timeout"):
                    advance(state, "upload-central", checkpoint)
                frozen = json.loads(checkpoint.read_bytes())
                with self.assertRaisesRegex(release["ReleaseError"], "reconcile"):
                    advance(frozen, "upload-central", checkpoint)
                self.assertEqual(json.loads(checkpoint.read_bytes()), frozen)

            status = {"deploymentId": deployment, "deploymentName": "foreign.zip",
                      "deploymentState": "PENDING", "purls": []}
            with patch.dict(advance.__globals__, {"central_transport": lambda: lambda *_: status}):
                with self.assertRaisesRegex(release["ReleaseError"], "different deployment or bundle"):
                    advance(frozen, "reconcile-central", checkpoint, deployment=deployment)
                status["deploymentName"] = state["centralBundle"]["file"]
                recovered = advance(frozen, "reconcile-central", checkpoint, deployment=deployment)
                self.assertEqual(recovered["centralDeployment"], deployment)
                self.assertEqual(recovered["state"], "Central Uploaded")
                self.assertTrue(recovered["pending"])
                self.assertFalse(recovered["centralUploadPending"])
                self.assertEqual(recovered["revision"], 4)
                status["deploymentState"] = "FAILED"
                rejected = advance(recovered, "validate-central", checkpoint)
                self.assertEqual(rejected["state"], "Central Validation Failed")
                status["deploymentState"] = "VALIDATED"
                with self.assertRaisesRegex(release["ReleaseError"], "different set of publications"):
                    advance(recovered, "validate-central", checkpoint)
                status["purls"] = [f"pkg:maven/io.komust/{artifact}@0.1.0" for artifact in release["CENTRAL"]]
                validated = advance(recovered, "validate-central", checkpoint)
                self.assertEqual(validated["state"], "Central Validated")

    def test_import_adapter_checks_workflow_approval_and_archive_digest(self):
        download = release["download_evidence"]
        candidate = {"commit": "a" * 40, "version": "0.1.0"}
        archive = io.BytesIO()
        with zipfile.ZipFile(archive, "w") as bundle:
            bundle.writestr("qualification-2-stage/example", "qualified bytes")
        payload = archive.getvalue()
        sha256 = "sha256:" + hashlib.sha256(payload).hexdigest()
        run = {
            "id": 19, "run_attempt": 2, "event": "workflow_dispatch", "path": release["WORKFLOW"],
            "head_sha": candidate["commit"], "conclusion": "success",
        }
        artifact = {"id": 123, "digest": sha256, "expired": False}
        reviewer = {"login": "maintainer", "id": 13}
        review = {"state": "approved", "comment": "Qualify 19/2", "user": reviewer,
                  "environments": [{"name": release["ENVIRONMENT"]}]}
        responses = {
            "actions/runs/19/attempts/2": run,
            "actions/runs/19/approvals": [review],
            "actions/runs/19/artifacts?name=qualified-release-2": {"artifacts": [artifact]},
        }
        with tempfile.TemporaryDirectory() as scratch, patch.dict(download.__globals__, {
            "github": responses.__getitem__, "command": lambda *args: payload,
        }):
            output = Path(scratch) / "evidence"
            imported = download(19, 2, candidate, output)
            self.assertEqual(imported["digest"], sha256)
            self.assertEqual(imported["reviewers"], [reviewer])
            self.assertEqual((output / "qualification-2-stage/example").read_text(), "qualified bytes")
            push = {"event": "push", "head_branch": "release-candidate/0.1.0",
                    "head_repository": {"full_name": release["REPOSITORY"]}}
            with patch.dict(run, push):
                pushed = Path(scratch) / "pushed"
                self.assertEqual(download(19, 2, candidate, pushed)["digest"], sha256)
                for fields in ({"head_branch": "release-candidate/0.2.0"},
                               {"head_branch": "main"}, {"head_repository": {"full_name": "fork/komust"}}):
                    with patch.dict(run, fields), self.assertRaisesRegex(release["ReleaseError"], "does not qualify"):
                        download(19, 2, candidate, Path(scratch) / "rejected")
            for record, key, wrong, message in (
                (artifact, "digest", "sha256:wrong", "artifact digest"),
                (review, "state", "rejected", "qualification approval"),
                (review, "comment", "Qualify 19/1", "qualification approval"),
                (review, "comment", "", "qualification approval"),
                (run, "path", "other.yml", "does not qualify"),
            ):
                with self.subTest(field=key), patch.dict(record, {key: wrong}):
                    with self.assertRaisesRegex(release["ReleaseError"], message):
                        download(19, 2, candidate, Path(scratch) / "rejected")
                    self.assertFalse((Path(scratch) / "rejected").exists())

            responses["actions/runs/19/approvals"].append({**review, "state": "rejected"})
            with self.assertRaisesRegex(release["ReleaseError"], "qualification approval"):
                download(19, 2, candidate, Path(scratch) / "contradictory")

    def test_dry_run_path_keeps_pending_and_terminal_states_distinct(self):
        transition = release["transition"]
        state = {"mode": "dry-run", "state": "Qualified Candidate", "revision": 1}
        actions = ["upload-central", "validate-central", "promote-central", "verify-central", "submit-portal", "check-portal",
                   "verify-publication", "prepare-release", "finalize"]
        for revision, action in enumerate(actions, 2):
            previous = state.copy()
            state = transition(state, action)
            self.assertEqual(previous["revision"], revision - 1)
            self.assertEqual(state["revision"], revision)
            if action in {"validate-central", "verify-central", "check-portal"}:
                pending = transition(previous, action, pending=True)
                self.assertEqual(pending["state"], previous["state"])
                self.assertTrue(pending["pending"])
                self.assertFalse(state["pending"])
        self.assertEqual(state["state"], "Dry-run complete")
        self.assertEqual(state["centralDeployment"], "simulated-central")
        self.assertEqual(state["portalSubmission"], "simulated-portal")
        with self.assertRaises(release["ReleaseError"]):
            transition(state, "finalize")

    def test_rejects_shortcuts_and_live_writes_without_changing_checkpoint(self):
        transition = release["transition"]
        state = {"mode": "dry-run", "state": "Central Validated", "revision": 3}
        original = state.copy()
        with self.assertRaises(release["ReleaseError"]):
            transition(state, "submit-portal")
        with self.assertRaises(release["ReleaseError"]):
            transition(state, "promote-central", pending=True)
        self.assertEqual(state, original)
        with self.assertRaises(release["ReleaseError"]):
            transition({**state, "mode": "live"}, "promote-central")

    def test_dry_run_refuses_registry_credentials_and_gradle_option_aliases(self):
        for key, value in {
            "GH_TOKEN": "canary", "MAVEN_CENTRAL_PASSWORD": "canary", "GRADLE_PUBLISH_SECRET": "canary",
            "KOMUST_QUALIFICATION_SIGNING_KEY": "canary", "ORG_GRADLE_PROJECT_signingKey": "canary",
            "JAVA_TOOL_OPTIONS": "-Dgradle.publish.secret=canary", "KOMUST_CENTRAL_SIGNING_KEY": "canary",
        }.items():
            with self.subTest(key=key), patch.dict(os.environ, {key: value}, clear=True):
                with self.assertRaisesRegex(release["ReleaseError"], "refuses release credentials") as caught:
                    release["require_no_dry_run_credentials"]()
                self.assertNotIn("canary", str(caught.exception))

    def test_process_crash_leaves_old_or_new_complete_checkpoint(self):
        save = release["save_checkpoint"]
        with tempfile.TemporaryDirectory() as scratch:
            path = Path(scratch) / "checkpoint.json"
            old, new = {"revision": 1}, {"revision": 2}
            for committed in (False, True):
                with self.subTest(replaced=committed):
                    save(path, old)
                    pid = os.fork()
                    if pid == 0:
                        def interrupt(source, destination):
                            if committed:
                                os.replace(source, destination)
                            os._exit(73)
                        save(path, new, replace=interrupt)
                        os._exit(74)
                    self.assertEqual(os.waitstatus_to_exitcode(os.waitpid(pid, 0)[1]), 73)
                    self.assertEqual(json.loads(path.read_bytes()), new if committed else old)


if __name__ == "__main__":
    unittest.main()
