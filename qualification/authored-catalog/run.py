#!/usr/bin/env python3
"""Replay the frozen fixture with one patch per ordinary Gradle invocation."""
import argparse
import json
import shutil
import subprocess
import tempfile
from pathlib import Path


def unique_patch(source, before, after):
    if source.count(before) != 1:
        raise ValueError(f"Expected exactly one occurrence of {before!r}")
    return source.replace(before, after, 1)


def apply_authored(source, edit):
    encoded = source.encode("utf-16-le")
    start, end = edit["startOffset"] * 2, edit["endOffset"] * 2
    if encoded[start:end].decode("utf-16-le") != edit["original"]:
        raise ValueError(f"Stale authored site {edit['id']}")
    return (encoded[:start] + edit["replacement"].encode("utf-16-le") + encoded[end:]).decode("utf-16-le")


def run_gradle(wrapper, project, evidence, name, options, expected_error=None):
    command = [
        str(wrapper), "-p", str(project), "--console=plain", "--rerun-tasks",
        "--no-build-cache", "--no-configuration-cache", "--max-workers=2", *options,
    ]
    print(name, flush=True)
    result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, check=False)
    (evidence / f"{name}.log").write_text(result.stdout)
    valid = (
        result.returncode == 0
        if expected_error is None
        else result.returncode != 0 and expected_error in result.stdout
    )
    if not valid:
        raise RuntimeError(f"{name} produced an unexpected result. See {evidence / (name + '.log')}")


def with_patch(path, original, edited, execute):
    path.write_text(edited)
    try:
        execute()
    finally:
        path.write_text(original)


def verify_matrix(args, project, fixture):
    gradle_args = [f"-PkomustTestMavenRepo={args.maven_repo}"]
    if args.offline:
        gradle_args.append("--offline")
    discovery_args = [*gradle_args, "-PqualificationExperimental", "--refresh-dependencies"]
    run_gradle(args.gradle, project, args.evidence, "discovery", ["mutationDiscover", "--all", *discovery_args])
    catalog_path = project / "build/komust/authored-edits-main.json"
    catalog = json.loads(catalog_path.read_text())["edits"]
    shutil.copyfile(catalog_path, args.evidence / "authored-edits.json")
    records = json.loads((fixture / "frozen.json").read_text())
    run_gradle(args.gradle, project, args.evidence, "original", ["test", *gradle_args])

    for record in records:
        if args.catalog_only and record["tier"] == "benchmark":
            continue
        key = record["key"]
        path = project / record["path"]
        original = path.read_text()
        edited = unique_patch(original, record["before"], record["after"])
        if record.get("operator"):
            matches = [
                edit for edit in catalog
                if edit["path"] == record["path"]
                and edit["operator"] == record["operator"]
                and edit["tier"] == record["tier"]
                and apply_authored(original, edit) == edited
            ]
            if len(matches) != 1:
                raise ValueError(f"Expected one discovered edit for {key}, found {len(matches)}")
            edited = apply_authored(original, matches[0])
        if key == "inline":
            inline = project / "inline"
            run_gradle(args.gradle, inline, args.evidence, "inline-original", [":lib:test", *gradle_args])
            with_patch(path, original, edited, lambda: run_gradle(
                args.gradle, inline, args.evidence, "inline-literal",
                [":lib:test", "-PqualificationLiteral=inline", *gradle_args],
            ))
            run_gradle(args.gradle, inline, args.evidence, "inline-restored", [":lib:test", *gradle_args])
        else:
            with_patch(path, original, edited, lambda: run_gradle(
                args.gradle, project, args.evidence, key, ["test", f"-PqualificationLiteral={key}", *gradle_args],
            ))

    verify_controls(args, project, catalog, gradle_args)
    run_gradle(args.gradle, project, args.evidence, "restored", ["test", *gradle_args])


def verify_controls(args, project, catalog, gradle_args):
    twins = [edit for edit in catalog if edit["path"].endswith("/Twin.kt")]
    if len(twins) != 4 or len({edit["id"] for edit in twins}) != 4:
        raise ValueError("Expected four identities for the two nested expressions in both Twin.kt files")
    for key, file, before in [
        ("left-inner", "left", "a + b"), ("left-outer", "left", "(a + b) + c"),
        ("right-inner", "right", "a + b"),
    ]:
        relative = f"src/main/kotlin/{file}/Twin.kt"
        edit = next(edit for edit in twins if edit["path"] == relative and edit["original"] == before)
        path = project / relative
        original = path.read_text()
        with_patch(path, original, apply_authored(original, edit), lambda: run_gradle(
            args.gradle, project, args.evidence, key,
            ["test", "--tests", "probe.IdentityTest", f"-PqualificationLiteral={key}", *gradle_args],
        ))
    if any("ordinaryCopy" in edit["declaration"] or edit["declaration"].endswith(".copy") for edit in catalog):
        raise ValueError("A generated copy member or ordinary copy call entered the catalog")

    for name, file, before, after, diagnostic in [
        ("invalid-smart-cast", "Cast.kt", "&&", "||", "Unresolved reference 'length'"),
        ("invalid-missing-minus", "Cost.kt", "a + b", "a - b", "minus"),
    ]:
        path = project / f"src/main/kotlin/checks/{file}"
        original = path.read_text()
        with_patch(path, original, unique_patch(original, before, after), lambda: run_gradle(
            args.gradle, project, args.evidence, name, ["test", *gradle_args], diagnostic,
        ))


def main():
    fixture = Path(__file__).resolve().parent
    repository = fixture.parent.parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gradle", type=Path, default=repository / "gradlew")
    parser.add_argument("--maven-repo", type=Path, default=repository / "build/test-maven")
    parser.add_argument("--evidence", required=True, type=Path)
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--catalog-only", action="store_true")
    args = parser.parse_args()
    args.gradle = args.gradle.resolve(strict=True)
    args.maven_repo = args.maven_repo.resolve(strict=True)
    args.evidence = args.evidence.resolve()
    args.evidence.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="komust-catalog-") as scratch:
        project = Path(scratch) / "project"
        shutil.copytree(fixture, project, ignore=shutil.ignore_patterns(".gradle", ".kotlin", "build", "__pycache__"))
        verify_matrix(args, project, fixture)


if __name__ == "__main__":
    main()
