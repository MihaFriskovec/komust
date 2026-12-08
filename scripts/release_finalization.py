"""Prepare, publish, and reconcile Komust's reviewed GitHub release."""

import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile


class FinalizationError(Exception):
    pass


def require(condition, message):
    if not condition:
        raise FinalizationError(message)


def sha256(file):
    with file.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def prepare(state, state_dir, save_json, repository, central_repository, portal_repository):
    require(state["state"] in {"Publication Verified", "Incomplete publication"}
            and state.get("versionConsumed") and not state.get("githubReview"),
            "Finalization requires a consumed version with a definitive verification outcome")
    candidate = state["candidate"]
    version = candidate["version"]
    incomplete = state["state"] == "Incomplete publication"
    stage = state_dir / state["evidence"] / f"qualification-{state['origin']['attempt']}-stage/build"
    directory = Path(tempfile.mkdtemp(prefix="release-review-", dir=state_dir))
    assets = directory / "assets"
    assets.mkdir()
    manifest = assets / "qualification-manifest.json"
    sbom = assets / f"komust-{version}-sbom.cdx.json"
    verification = assets / "publication-verification.json"
    shutil.copyfile(stage / "qualification/qualification-manifest.json", manifest)
    shutil.copyfile(stage / "qualification/distribution-sbom.json", sbom)
    coordinates = json.loads(manifest.read_bytes())["coordinates"]
    if report := state.get("publicationVerification"):
        shutil.copyfile(state_dir / report["path"], verification)
        require(sha256(verification) == report["sha256"], "Verification report has changed")
        record = json.loads(verification.read_bytes())
        require(record["candidate"] == candidate and record["outcome"] == ("failed" if incomplete else "passed"),
                "Verification report does not match the candidate outcome")
    else:
        require(incomplete, "Successful finalization requires the publication verification report")
        central = dict(state.get("centralPublicFiles", {}))
        portal = dict(state.get("portalPublicFiles", {}))
        for coordinate in coordinates:
            group, artifact = coordinate["group"], coordinate["artifact"]
            base = f"{group.replace('.', '/')}/{artifact}/{version}"
            is_marker = artifact.endswith(".gradle.plugin")
            results = portal if is_marker or artifact == "komust-gradle-plugin" else central
            registry = portal_repository if results is portal else central_repository
            for file in coordinate["files"]:
                path = f"{base}/{file['name']}"
                results.setdefault(path, {"url": f"{registry}/{path}", "status": "not observed"})
        record = {"schemaVersion": "1.0.0", "candidate": candidate, "outcome": "failed",
                  "qualification": state["origin"],
                  "failure": {"centralStatus": state.get("centralStatus"), "portalOutcome": state.get("portalOutcome"),
                              "portalRejectionSha256": state.get("portalRejectionSha256")},
                  "registries": {"mavenCentral": central, "gradlePluginPortal": portal},
                  "consumer": {"status": "not run"}}
        save_json(verification, record)

    sums = assets / "SHA256SUMS"
    sums.write_text("".join(f"{sha256(file)}  {file.name}\n" for file in sorted(assets.iterdir())))
    notes = (stage / "release/notes.md").read_text()
    if incomplete:
        failures = record.get("failure", {})
        summary = ["**Incomplete publication — do not use this version.**", "",
                   f"Consumer verification: {record['consumer']['status']}."]
        if outcome := failures.get("portalOutcome"):
            summary.append(f"Gradle Plugin Portal submission: {outcome}.")
        notes = "\n".join(summary) + "\n\n" + notes
    notes = notes.rstrip() + "\n\n### Registry artifacts\n\n"
    for coordinate in coordinates:
        group, artifact = coordinate["group"], coordinate["artifact"]
        is_portal = artifact == "komust-gradle-plugin" or artifact.endswith(".gradle.plugin")
        registry = portal_repository if is_portal else central_repository
        base = f"{group.replace('.', '/')}/{artifact}/{version}"
        label = f"{group}:{artifact}:{version}"
        notes += f"- [{label}]({registry}/{base}/{artifact}-{version}.pom)\n"
    if incomplete:
        notes += "\n### Observed publication results\n"
        for registry, observations in record["registries"].items():
            notes += f"\n**{registry}**\n\n"
            notes += "".join(f"- `{Path(path).name}` — {file['status']}\n"
                             for path, file in sorted(observations.items()))
    notes += "\n### Release evidence\n\n"
    tag = f"v{version}"
    for file in sorted(assets.iterdir()):
        notes += f"- [{file.name}](https://github.com/{repository}/releases/download/{tag}/{file.name})\n"
    notes_file = directory / "release-notes.md"
    notes_file.write_text(notes)
    prerelease = incomplete or "-" in version
    review = {"schemaVersion": 1, "candidate": candidate, "tag": tag, "incomplete": incomplete,
              "title": f"Komust {version}" + (" — incomplete, do not use" if incomplete else ""),
              "prerelease": prerelease, "makeLatest": "false" if prerelease else "legacy",
              "notesSha256": sha256(notes_file),
              "assets": {file.name: {"sha256": sha256(file), "size": file.stat().st_size}
                         for file in sorted(assets.iterdir())}}
    review_file = directory / "release-review.json"
    for file in [notes_file, *assets.iterdir()]:
        with file.open("rb") as stream:
            os.fsync(stream.fileno())
    fd = os.open(assets, os.O_RDONLY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)
    save_json(review_file, review)
    return {**state, "state": "Finalizing", "pending": False, "lastAction": "prepare-release",
            "revision": state["revision"] + 1,
            "githubReview": {"directory": directory.name, "sha256": sha256(review_file)}}


def read_review(state, state_dir):
    reference = state["githubReview"]
    directory = state_dir / reference["directory"]
    file = directory / "release-review.json"
    require(sha256(file) == reference["sha256"], "Local release review changed")
    review = json.loads(file.read_bytes())
    require(review["candidate"] == state["candidate"], "Release review belongs to a different candidate")
    assets = directory / "assets"
    require({file.name for file in assets.iterdir()} == set(review["assets"]), "Reviewed asset set changed")
    for name, metadata in review["assets"].items():
        require(sha256(assets / name) == metadata["sha256"], f"Reviewed asset changed: {name}")
    notes = directory / "release-notes.md"
    require(sha256(notes) == review["notesSha256"], "Reviewed release notes changed")
    return directory, {**review, "body": notes.read_text()}


class GitHub:
    def __init__(self, repository, root, env):
        self.repository = repository
        self.root = root
        self.env = env

    def run(self, *args, data=None):
        return subprocess.run(args, cwd=self.root, env=self.env, input=data, capture_output=True, check=False)

    def json(self, method, path, *, data=None, missing=False):
        result = self.run("gh", "api", "--hostname", "github.com", "--include", "--method", method, path,
                          *(("--header", "Content-Type: application/json", "--input", "-")
                            if data is not None else ()), data=data)
        headers, _, body = result.stdout.partition(b"\r\n\r\n" if b"\r\n\r\n" in result.stdout else b"\n\n")
        if missing and re.match(rb"HTTP/\S+ 404\b", headers):
            return None
        require(result.returncode == 0 and bool(body), f"GitHub could not confirm {method} {path}")
        return json.loads(body)

    def immutability(self):
        return self.json("GET", f"repos/{self.repository}/immutable-releases")["enabled"] is True

    def tag(self, name):
        return self.json("GET", f"repos/{self.repository}/git/ref/tags/{name}", missing=True)

    def releases_for(self, name):
        result = self.run("gh", "api", "--hostname", "github.com", "--method", "GET", "--paginate", "--slurp",
                          f"repos/{self.repository}/releases?per_page=100")
        require(result.returncode == 0, "Could not read all GitHub releases and drafts")
        return [release for page in json.loads(result.stdout) for release in page if release["tag_name"] == name]

    def annotated_object(self, tag, commit, message):
        identity = self.run("git", "var", "GIT_COMMITTER_IDENT")
        require(identity.returncode == 0, "Configure the Git tagger name and email")
        tagger = identity.stdout.decode().strip()
        annotation = f"object {commit}\ntype commit\ntag {tag}\ntagger {tagger}\n\n{message}\n"
        result = self.run("git", "mktag", data=annotation.encode())
        require(result.returncode == 0, "Could not create the reviewed annotated tag object")
        return result.stdout.decode().strip()

    def push_tag(self, tag, object_id):
        result = self.run("git", "-c", "credential.helper=", "-c", "credential.helper=!gh auth git-credential",
                          "push", "--porcelain", f"https://github.com/{self.repository}.git",
                          f"{object_id}:refs/tags/{tag}")
        require(result.returncode == 0, "Tag push outcome is unresolved. Reconcile before another write")

    def create_draft(self, review):
        body = {"tag_name": review["tag"], "target_commitish": review["candidate"]["commit"],
                "name": review["title"], "body": review["body"], "prerelease": review["prerelease"], "draft": True}
        self.json("POST", f"repos/{self.repository}/releases", data=json.dumps(body).encode())

    def upload(self, release_id, file):
        # The uploads endpoint is separate from the API host used for release metadata.
        result = self.run("gh", "api", "--hostname", "github.com", "--method", "POST",
                          f"https://uploads.github.com/repos/{self.repository}/releases/{release_id}/assets?name={file.name}",
                          "--header", "Content-Type: application/octet-stream",
                          "--header", f"Content-Length: {file.stat().st_size}", "--input", str(file))
        require(result.returncode == 0, "Asset upload outcome is unresolved. Reconcile before another write")

    def publish(self, release_id, review):
        body = {"draft": False, "make_latest": review["makeLatest"]}
        self.json("PATCH", f"repos/{self.repository}/releases/{release_id}", data=json.dumps(body).encode())

    def attestations_verified(self, tag, commit, release_id, assets):
        repository = f"github.com/{self.repository}"
        result = self.run("gh", "release", "verify", tag, "--repo", repository, "--format", "json")
        if result.returncode:
            return False
        statement = json.loads(result.stdout)["verificationResult"]["statement"]
        predicate = statement["predicate"]
        purl = f"pkg:github/{self.repository.lower()}@{tag}"
        require(predicate["repository"].lower() == self.repository.lower()
                and predicate["tag"] == tag and str(predicate["databaseId"]) == str(release_id)
                and any(subject.get("uri", "").lower() == purl.lower() and subject["digest"].get("sha1") == commit
                        for subject in statement["subject"]),
                "GitHub attestation identifies a different release or commit")
        return all(self.run("gh", "release", "verify-asset", tag, str(file), "--repo", repository).returncode == 0
                   for file in sorted(assets.iterdir()))


def observe(state, review, remote):
    tag = review["tag"]
    tag_ref = remote.tag(tag)
    if tag_ref:
        require(tag_ref["ref"] == f"refs/tags/{tag}" and tag_ref["object"]["type"] == "tag"
                and tag_ref["object"]["sha"] == state.get("githubTagObject"),
                "GitHub has a different or lightweight tag for this version")
    releases = remote.releases_for(tag)
    require(len(releases) <= 1, "GitHub returned multiple releases for this tag")
    if not releases:
        require(not state.get("githubReleaseId"), "The recorded GitHub draft or release is missing")
        return bool(tag_ref), None, set()
    release = releases[0]
    pending_step = (state.get("githubPending") or {}).get("step")
    require(tag_ref and (release["id"] == state.get("githubReleaseId") or pending_step == "draft"),
            "GitHub has a release that is unrelated to the recorded finalization")
    require(release["name"] == review["title"] and release["body"] == review["body"]
            and release["prerelease"] is review["prerelease"], "The GitHub release differs from the reviewed payload")
    names = set()
    for asset in release["assets"]:
        name = asset["name"]
        expected = review["assets"].get(name)
        require(name not in names and expected and asset["state"] == "uploaded"
                and asset["size"] == expected["size"] and asset["digest"] == f"sha256:{expected['sha256']}",
                f"GitHub has an unexpected or changed release asset: {name}")
        names.add(name)
    if not release["draft"]:
        require((pending_step == "publish" or state["state"] in {"Public Release", "Incomplete publication finalized"})
                and release["immutable"] is True and names == set(review["assets"]),
                "GitHub published a release without the reviewed immutable payload")
    return bool(tag_ref), release, names


def advance(state, checkpoint, confirmation, remote, save_json, *, reconcile=False):
    require(state["state"] == "Finalizing", "Prepare the local release review before finalization")
    directory, review = read_review(state, checkpoint.parent)
    tag = review["tag"]
    commit = review["candidate"]["commit"]
    review_hash = state["githubReview"]["sha256"]
    pending = state.get("githubPending")
    require(reconcile == bool(pending),
            "Reconcile the pending GitHub write" if pending else "No pending GitHub write to reconcile")
    if not reconcile:
        require(confirmation == f"{tag} {commit} {review_hash}",
                "Confirm the reviewed tag, target commit, and release review SHA-256")
        require(remote.immutability(), "Enable immutable releases on GitHub before finalization")
    tag_exists, release, assets = observe(state, review, remote)
    updated = {**state, "revision": state["revision"] + 1,
               "lastAction": "reconcile-finalization" if reconcile else "finalize"}
    if pending:
        step = pending["step"]
        completed = {"tag": tag_exists, "draft": bool(release),
                     "asset": pending.get("name") in assets, "publish": bool(release and not release["draft"])}[step]
        if not completed:
            return updated
        if step == "draft":
            updated["githubReleaseId"] = release["id"]
        if step == "publish":
            if not remote.attestations_verified(tag, commit, release["id"], directory / "assets"):
                return updated
            updated.update(state=("Incomplete publication finalized" if review["incomplete"] else "Public Release"),
                           githubReleaseUrl=release["html_url"], githubAttestationsVerified=True)
        return {**updated, "githubPending": None, "pending": False}

    if not tag_exists:
        tag_object = remote.annotated_object(tag, commit, f"Komust {tag}\n\nRelease review SHA-256 {review_hash}")
        updated["githubTagObject"] = tag_object
        pending = {"step": "tag"}
    elif not release:
        pending = {"step": "draft"}
    elif names := sorted(set(review["assets"]) - assets):
        pending = {"step": "asset", "name": names[0]}
    else:
        pending = {"step": "publish"}
    started = {**updated, "githubPending": pending, "pending": True}
    save_json(checkpoint, started)
    print(f"{tag} ({commit}) GitHub {pending['step']}", flush=True)
    if pending["step"] == "tag":
        remote.push_tag(tag, tag_object)
    elif pending["step"] == "draft":
        remote.create_draft(review)
    elif pending["step"] == "asset":
        remote.upload(release["id"], directory / "assets" / pending["name"])
    else:
        remote.publish(release["id"], review)
    return started
