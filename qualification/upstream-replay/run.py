#!/usr/bin/env python3
"""Compare three frozen upstream edits through the installed Komust Gradle plugin."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import zipfile
from xml.etree import ElementTree


ARCHIVE_SHA256 = '94ef166e337bf7bfc66d793b334f92d3d711cd5282dd8bf64c96506333155ecb'
FIXTURE = Path(__file__).resolve().parent
ROOT = FIXTURE.parents[1]
SPECIMENS = {
    'okio': {
        'pin': '4df5c8ceed5ff3a3491b71c44a3ae07560a11946',
        'source': 'Path.kt',
        'line': 253,
        'anchor': 'other.bytes == DOT',
        'before': '==',
        'after': '!=',
        'class': 'okio.internal.-Path',
        'dependencies': ['com.squareup.okio:okio-jvm:3.9.1'],
        'friendJar': 'okio-jvm-',
        'witness': 'relativeUnixDot',
        'tests': 2,
        'traces': ['OBS path=Users/jesse/hello.txt', 'OBS path=../Users/jesse/hello.txt'],
    },
    'spring': {
        'pin': 'df817364b2957f8bf0203f376d1333585e585e12',
        'source': 'WebTestClientExtensions.kt',
        'line': 79,
        'anchor': 'expectBodyList(object : ParameterizedTypeReference<E>() {})',
        'before': 'object : ParameterizedTypeReference<E>() {}',
        'after': 'E::class.java',
        'class': 'org.springframework.test.web.reactive.server.WebTestClientExtensionsKt',
        'dependencies': ['org.springframework:spring-test:7.0.9', 'org.springframework:spring-webflux:7.0.9'],
        'friendJar': None,
        'witness': 'nullableNestedList',
        'tests': 1,
        'traces': ['OBS overload=expectBodyList java.util.List<? extends java.lang.String>',
                   'OBS overload=expectBodyList java.util.List'],
    },
    'coroutines': {
        'pin': '997d2f231fa0a857579f1c370e930a9c1dedd8e5',
        'source': 'Errors.kt',
        'line': 84,
        'anchor': 'unwrap(job.getCancellationException()) == unwrap(this)',
        'before': '==',
        'after': '!=',
        'class': 'kotlinx.coroutines.flow.FlowKt__ErrorsKt',
        'dependencies': ['org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.10.2'],
        'friendJar': 'kotlinx-coroutines-core-jvm-',
        'witness': 'upstreamCancellation',
        'tests': 1,
        'traces': ['OBS cancellation=[false, false, true, false]',
                   'OBS cancellation=[false, false, false, true]'],
    },
}
HELPER = 'package measured\n\ninternal fun qualificationHelper() = "{}"\n'
BINDING = """
 @org.junit.jupiter.api.BeforeEach
 fun recordJVMInputs() {{
  val binary = Class.forName("{binary}", false, javaClass.classLoader)
  val path = "/" + binary.name.replace('.', '/') + ".class"
  val major = java.io.DataInputStream(checkNotNull(binary.getResourceAsStream(path))).use {{
   check(it.readInt() == 0xCAFEBABE.toInt())
   it.readUnsignedShort()
   it.readUnsignedShort()
  }}
  println("OBS binding=" + binary.name + " target=" + major + " origin=" +
      binary.protectionDomain.codeSource.location)
  println("OBS helper=" + qualificationHelper())
 }}
"""


def write_json(path, value):
    path.write_text(json.dumps(value, indent=2) + '\n', encoding='utf-8')


def source_inputs(bundle, name, specimen):
    source = 'src/main/kotlin/' + specimen['source']
    base = f'sources/{name}'
    original = bundle.read(f'{base}/baseline/{source}').decode('utf-8')
    literal = bundle.read(f'{base}/literal/{source}').decode('utf-8')
    anchor = specimen['anchor']
    before, after = specimen['before'], specimen['after']
    if original.count(anchor) != 1 or anchor.count(before) != 1:
        raise ValueError(f'{name}: expected one occurrence of the frozen edit')
    start = original.index(anchor) + anchor.index(before)
    end = start + len(before)
    if original.count('\n', 0, start) + 1 != specimen['line'] or original[:start] + after + original[end:] != literal:
        raise ValueError(f'{name}: patch differs from the archived literal')
    offsets = [len(original[:point].encode('utf-16-le')) // 2 for point in (start, end)]
    edit = dict(path=source, startOffset=offsets[0], endOffset=offsets[1], original=before, replacement=after)
    witness = bundle.read(f'{base}/test/Witness.kt').decode('utf-8')
    if witness.count('class Witness {') != 1:
        raise ValueError(f'{name}: the pinned witness class is missing')
    return edit, original, witness.replace('class Witness {', 'class Witness {' + BINDING.format(binary=specimen['class']))


def prepare(project, name, specimen, edit, original, witness):
    shutil.copy2(ROOT / 'gradlew', project)
    shutil.copytree(ROOT / 'gradle/wrapper', project / 'gradle/wrapper')
    for path in (FIXTURE / 'fixture').iterdir():
        shutil.copy2(path, project)
    write_json(project / 'specimen.json', dict(specimen, name=name))
    source = project / edit['path']
    source.parent.mkdir(parents=True)
    source.write_text(original, encoding='utf-8')
    tests = project / 'src/test/kotlin/measured'
    tests.mkdir(parents=True)
    (tests / 'Witness.kt').write_text(witness, encoding='utf-8')
    return tests / 'QualificationHelper.kt'


def process_tree_rss(root_pid):
    output = subprocess.check_output(['/bin/ps', '-axo', 'pid=,ppid=,rss='], text=True)
    processes = [tuple(map(int, line.split())) for line in output.splitlines() if line.strip()]
    descendants = {root_pid}
    while True:
        children = {pid for pid, parent, _ in processes if parent in descendants}
        if children <= descendants:
            return sum(rss for pid, _, rss in processes if pid in descendants)
        descendants.update(children)


def gradle(project, evidence, args, flags, env):
    evidence.mkdir()
    run_env = dict(env, KOMUST_QUALIFICATION_OUTPUT=str(evidence))
    command = ['./gradlew', '--no-daemon', '--console=plain', '--max-workers=1',
               '--no-build-cache', '--no-configuration-cache', *flags, *args]
    peak = 0
    rss_samples = 0
    started = time.monotonic()
    with (evidence / 'gradle.log').open('w', encoding='utf-8') as log:
        with subprocess.Popen(command, cwd=project, env=run_env, stdout=log, stderr=subprocess.STDOUT) as process:
            while process.poll() is None:
                rss = process_tree_rss(process.pid)
                if rss > 0:
                    peak = max(peak, rss)
                    rss_samples += 1
                time.sleep(0.1)
    metrics = dict(command=command, directory=str(project), exitCode=process.returncode,
                   seconds=round(time.monotonic() - started, 3), peakProcessTreeRssKiB=peak or None, rssSamples=rss_samples)
    write_json(evidence / 'run.json', metrics)
    return metrics


def verify_report(specimen, edit, report, evidence, helper):
    measured_edit = report['edit']
    if {field: measured_edit[field] for field in edit} != edit:
        raise ValueError('the replay reported a different authored edit')
    verdict = report['verdict']
    if report.get('backend') != 'literal' or not report.get('routingReason'):
        raise ValueError('the unqualified upstream site requires a recorded literal fallback')
    if verdict['status'] != 'KILLED' or verdict['taskPath'] != ':test' or verdict['cutoff']:
        raise ValueError(f'incomplete ordinary verdict: {verdict}')
    if f"[method:{specimen['witness']}()]" not in verdict['eventId']:
        raise ValueError('an unexpected test killed the literal edit')
    for stage, edited in [('original', False), ('literal', True), ('confirmation', True), ('restored', False)]:
        run, = [run for run in report['runs'] if run['stage'] == stage.upper()]
        if run['taskPath'] != ':test' or not run['complete'] or run['exitCode'] != int(edited):
            raise ValueError(f'{stage}: incomplete ordinary test run')
        folder = evidence / stage
        xml, = sorted(folder.glob('TEST-*.xml'))
        suite = ElementTree.parse(xml).getroot()
        if int(suite.attrib['tests']) != specimen['tests'] or int(suite.attrib['failures']) != int(edited):
            raise ValueError(f'{stage}: unexpected JUnit test counts')
        output = '\n'.join(element.text or '' for element in suite.iter('system-out'))
        traces = output.splitlines()
        if specimen['traces'][int(edited)] not in traces or f'OBS helper={helper}' not in traces:
            raise ValueError(f'{stage}: the pinned semantic trace or helper marker is missing')
        binding = f"OBS binding={specimen['class']} target=65 origin="
        if not any(line.startswith(binding) and '/build/classes/kotlin/main/' in line for line in traces):
            raise ValueError(f'{stage}: the test did not load the pinned JVM binding from its own main output')
        roots = json.loads((folder / 'gradle.json').read_text(encoding='utf-8'))
        if not roots['testRoots']:
            raise ValueError(f'{stage}: Gradle registered no test class roots')


def measure(args, name, specimen, edit, original, witness, env):
    evidence = args.evidence / name
    evidence.mkdir()
    write_json(evidence / 'specimen.json', dict(specimen, edit=edit))
    flags = ['--no-watch-fs', *(['--offline'] if args.offline else [])]
    command = ['mutationReplay', '--qualified-ir', '--test-task', ':test',
               '--source', edit['path'], '--start-offset', str(edit['startOffset']),
               '--end-offset', str(edit['endOffset']), '--original', edit['original'],
               '--replacement', edit['replacement']]
    with tempfile.TemporaryDirectory(prefix=f'komust-qualification-{name}-') as scratch:
        project = Path(scratch)
        helper = prepare(project, name, specimen, edit, original, witness)
        phases = [('clean', 'control')]
        if args.repeat:
            phases.extend([('warm-unchanged', 'control'), ('warm-changed-helper', 'changed-helper')])
        results = {}
        if args.inventory_only:
            phases = []
        for phase, marker in phases:
            if phase != 'warm-unchanged':
                helper.write_text(HELPER.format(marker), encoding='utf-8')
            destination = evidence / phase
            metrics = gradle(project, destination, command, flags, env)
            report_path = project / 'build/komust/replay.json'
            if report_path.is_file():
                shutil.copy2(report_path, destination)
            if metrics['exitCode'] or not report_path.is_file():
                raise ValueError(f'{phase}: replay did not complete, see {destination / "gradle.log"}')
            report = json.loads(report_path.read_text(encoding='utf-8'))
            verify_report(specimen, edit, report, destination, marker)
            results[phase] = dict(metrics, backend=report['backend'], verdict=report['verdict'],
                                  identity=report['edit']['id'])
            write_json(evidence / 'samples.json', results)
        if args.inventory_only:
            helper.write_text(HELPER.format('control'), encoding='utf-8')
        inventory = evidence / 'inventory'
        metrics = gradle(project, inventory, ['mutationDiscover', '--all', 'compileKomustKotlin', '--continue'], flags, env)
        for filename in ['authored-edits-main.json', 'mutants-main.json']:
            source = project / 'build/komust' / filename
            if source.is_file():
                shutil.copy2(source, inventory)
        if metrics['exitCode'] or not (inventory / 'mutants-main.json').is_file():
            raise ValueError(f'mutation compilation inventory is incomplete, see {inventory / "gradle.log"}')
        class_file = specimen['class'].replace('.', '/') + '.class'
        binary = project / 'build/komust/classes/main' / class_file
        header = binary.read_bytes()[:8]
        if header[:4] != bytes.fromhex('cafebabe') or int.from_bytes(header[6:], 'big') != 65:
            raise ValueError('expected Java 21 classfile output in the mutation compilation')
        write_json(inventory / 'binding.json', dict(jvmClass=specimen['class'], classFile=class_file,
                                                    classMajor=65, sha256=hashlib.sha256(binary.read_bytes()).hexdigest()))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--archive', required=True, type=Path, help='preserved Experiment 7 version-evidence.zip')
    parser.add_argument('--evidence', required=True, type=Path, help='new output directory')
    parser.add_argument('--project', choices=SPECIMENS, action='append', help='defaults to all three scoped projects')
    parser.add_argument('--kotlin', choices=['2.4.0', '2.4.21'], default='2.4.0')
    parser.add_argument('--maven-repo', type=Path, default=ROOT / 'build/test-maven')
    parser.add_argument('--offline', action='store_true')
    parser.add_argument('--repeat', action='store_true', help='also measure unchanged and changed-helper requests')
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument('--plan', action='store_true', help='validate the archive and frozen inputs without running Gradle')
    modes.add_argument('--inventory-only', action='store_true', help='record compiler manifests without replaying tests')
    args = parser.parse_args()
    digest = hashlib.sha256(args.archive.read_bytes()).hexdigest()
    if digest != ARCHIVE_SHA256:
        parser.error(f'unrecognized Experiment 7 evidence archive (SHA-256 {digest})')
    args.evidence = args.evidence.resolve()
    args.evidence.mkdir(parents=True)
    env = dict(os.environ, KOMUST_QUALIFICATION_KOTLIN=args.kotlin,
               KOMUST_REPLAY_TEST_MAVEN=str(args.maven_repo.resolve()))
    failed = False
    with zipfile.ZipFile(args.archive) as bundle:
        for name in dict.fromkeys(args.project or SPECIMENS):
            specimen = SPECIMENS[name]
            print(f'{name} on Kotlin {args.kotlin}', flush=True)
            edit, original, witness = source_inputs(bundle, name, specimen)
            if args.plan:
                write_json(args.evidence / f'{name}.json', dict(specimen, edit=edit))
                continue
            try:
                measure(args, name, specimen, edit, original, witness, env)
            except (ValueError, OSError) as error:
                print(f'{name}: {error}', flush=True)
                write_json(args.evidence / name / 'incomplete.json', dict(reason=str(error)))
                failed = True
    return int(failed)


if __name__ == '__main__':
    raise SystemExit(main())
