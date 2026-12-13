#!/usr/bin/env python3
"""Every pin this project's supply chain rests on, checked before a build.

    python3 -I scripts/check_pins.py

- every action in .github/workflows/ and .github/actions/ is named by a
  full commit SHA with its version in a comment
  (`uses: owner/repo@<40 hex> # vX.Y.Z`); local actions (`./...`) are this
  repository's own;
- the Gradle build names exact versions: no `+`, no `latest.release`, no
  ranges, no SNAPSHOT, no repository besides Google's Maven, Maven Central
  and the Gradle plugin portal;
- the app has no library dependency (only `testImplementation` of JUnit):
  what is in the APK is this repository's code;
- android/gradle/wrapper/gradle-wrapper.properties (read by F-Droid's
  build server) names the Gradle CI uses (.github/actions/android-toolchain),
  with its SHA-256;
- the store texts F-Droid reads (fastlane/metadata/android/<locale>/) are
  within F-Droid's limits, android/gradle.properties' companion.versionCode
  is companion.version's, and that version has its
  changelogs/<versionCode>.txt.

Exits 1 with one line per finding.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
USES = re.compile(r"^\s*(?:-\s*)?uses:\s*(\S+)(.*)$")
PINNED = re.compile(r"^[A-Za-z0-9_.-]+/[A-Za-z0-9_./-]+@[0-9a-f]{40}$")
VERSION = re.compile(r"#\s*v\d+(\.\d+)*\b")
DEPENDENCY = re.compile(r'^\s*(\w+)\(\s*"([^"]+)"\s*\)', re.M)
ALLOWED_DEPENDENCIES = {("testImplementation", "junit:junit:4.13.2")}
REPOSITORIES = {"google", "mavenCentral", "gradlePluginPortal"}


def workflows(problems):
    github = ROOT / ".github"
    files = sorted(github.glob("workflows/*.y*ml")) + sorted(github.glob("actions/*/action.y*ml"))
    for path in files:
        for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            found = USES.match(line)
            if not found:
                continue
            target, rest = found.group(1), found.group(2)
            where = f"{path.relative_to(ROOT)}:{number}"
            if target.startswith("./"):
                continue
            if not PINNED.match(target):
                problems.append(f"{where}: {target} is not pinned by a commit SHA")
            elif not VERSION.search(rest):
                problems.append(f"{where}: {target} has no version comment (# vX.Y.Z)")


def gradle(problems):
    for path in sorted((ROOT / "android").rglob("*.gradle.kts")):
        text = path.read_text(encoding="utf-8")
        where = path.relative_to(ROOT)
        for bad in ("+\"", "latest.", "SNAPSHOT", "[", "mavenLocal", "jcenter", "maven(", "maven {"):
            if bad in text:
                problems.append(f"{where}: {bad!r}: versions must be exact, repositories the known three")
        for v in re.findall(r'version\s+"([^"]+)"', text):
            if not re.fullmatch(r"\d+\.\d+\.\d+", v):
                problems.append(f"{where}: plugin version {v} is not exact")
        block = re.search(r"^dependencies\s*\{(.*?)^\}", text, re.M | re.S)
        if block:
            for conf, coord in DEPENDENCY.findall(block.group(1)):
                if (conf, coord) not in ALLOWED_DEPENDENCIES:
                    problems.append(f"{where}: dependency {conf}({coord}) is not on the list in scripts/check_pins.py")
        for repo in re.findall(r"^\s*(\w+)\s*(?:\{|\(\))", text, re.M):
            if repo.endswith(("Central", "Portal")) or repo == "google":
                if repo not in REPOSITORIES:
                    problems.append(f"{where}: repository {repo}")


def wrapper(problems):
    action = (ROOT / ".github/actions/android-toolchain/action.yml").read_text(encoding="utf-8")
    ci = re.search(r'gradle-version:.*?default:\s*"([^"]+)"', action, re.S)
    props = (ROOT / "android/gradle/wrapper/gradle-wrapper.properties").read_text(encoding="utf-8")
    url = re.search(r"^distributionUrl=.*/gradle-([0-9.]+)-bin\.zip$", props, re.M)
    if not ci or not url or url.group(1) != ci.group(1):
        problems.append("android/gradle/wrapper/gradle-wrapper.properties: not the Gradle of .github/actions/android-toolchain")
    if not re.search(r"^distributionSha256Sum=[0-9a-f]{64}$", props, re.M):
        problems.append("android/gradle/wrapper/gradle-wrapper.properties: no distributionSha256Sum")


LIMITS = {"title.txt": 50, "short_description.txt": 80, "full_description.txt": 4000}


def store(problems):
    props = (ROOT / "android/gradle.properties").read_text(encoding="utf-8")
    version = re.search(r"^companion\.version=(\d+)\.(\d+)\.(\d+)", props, re.M)
    code = int(version.group(1)) * 10000 + int(version.group(2)) * 100 + int(version.group(3))
    declared = re.search(r"^companion\.versionCode=(\d+)$", props, re.M)
    if not declared or int(declared.group(1)) != code:
        problems.append(f"android/gradle.properties: companion.versionCode is not {code} (companion.version's)")
    locales = sorted((ROOT / "fastlane/metadata/android").iterdir())
    if not locales:
        problems.append("fastlane/metadata/android: no locale")
    for locale in locales:
        for name, limit in LIMITS.items():
            path = locale / name
            if not path.is_file():
                problems.append(f"{path.relative_to(ROOT)}: missing")
            elif len(path.read_text(encoding="utf-8").strip()) > limit:
                problems.append(f"{path.relative_to(ROOT)}: over {limit} characters")
        changelogs = locale / "changelogs"
        for path in sorted(changelogs.glob("*.txt")):
            if len(path.read_text(encoding="utf-8").strip()) > 500:
                problems.append(f"{path.relative_to(ROOT)}: over 500 characters")
        if locale.name == "en-US" and not (changelogs / f"{code}.txt").is_file():
            problems.append(f"{changelogs.relative_to(ROOT)}/{code}.txt: missing (companion.version's versionCode)")


def main():
    problems = []
    workflows(problems)
    gradle(problems)
    wrapper(problems)
    store(problems)
    for problem in problems:
        print(problem)
    if problems:
        return 1
    print("pins: the actions and the Gradle build are pinned")
    return 0


if __name__ == "__main__":
    sys.exit(main())
