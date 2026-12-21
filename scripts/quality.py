"""Writes the Code Quality report as Markdown, to stdout and to the `report` step output.

Run after `./gradlew koverXmlReport`. Set QUALITY_BASE to a checkout of the base commit, with its own Kover report, to
compare against it. KM names the Kimün binary and DETEKT_SARIF / DETEKT_BASE_SARIF name Detekt results (all advisory).
"""

import json
import os
import re
import subprocess
import sys
import uuid
import xml.etree.ElementTree as ET
from pathlib import Path

SOURCE = "src/commonMain/kotlin"
REPORT = "build/reports/kover/report.xml"
LIMIT = 15
PATCH_MINIMUM = 80


def properties(root="."):
    lines = Path(root, "gradle.properties").read_text(encoding="utf-8").splitlines()
    pairs = (line.split("=", 1) for line in lines if "=" in line and not line.lstrip().startswith("#"))
    return {key.strip(): value.strip() for key, value in pairs}


def coverage(root="."):
    """Report-level counters as {type: (covered, total)} for LINE, METHOD and BRANCH."""
    report = ET.parse(Path(root, REPORT)).getroot()
    counters = {}
    for counter in report.findall("counter"):
        covered, missed = int(counter.get("covered")), int(counter.get("missed"))
        counters[counter.get("type")] = (covered, covered + missed)
    return counters


def percent(covered, total):
    return covered * 10000 // total / 100 if total else 100.0


def line_hits(root="."):
    """{source path: {line: covered}} from Kover's per-line data."""
    report = ET.parse(Path(root, REPORT)).getroot()
    hits = {}
    for package in report.findall("package"):
        for source in package.findall("sourcefile"):
            path = f"{SOURCE}/{package.get('name')}/{source.get('name')}"
            hits[path] = {int(line.get("nr")): int(line.get("ci")) > 0 for line in source.findall("line")}
    return hits


def added_lines(diff):
    """{path: set of line numbers} on the new side of a zero-context diff. Deletions and pure renames add nothing."""
    files, lines = {}, None
    for line in diff.split("\n"):
        if line.startswith("diff --git "):
            lines = None
        if lines is None and line.startswith("+++ b/"):
            lines = files.setdefault(line[6:].rstrip("\t"), set())
        hunk = re.match(r"^@@ -[\d,]+ \+(\d+)(?:,(\d+))? @@", line)
        if hunk and lines is not None:
            start, count = int(hunk[1]), int(hunk[2] or 1)
            lines.update(range(start, start + count))
    return files


def patch_coverage(changes, hits):
    """Coverage of added executable lines: lines Kover reports on, which skips comments and declarations."""
    executable = [(path, line, covered) for path, lines in hits.items()
                  for line, covered in lines.items() if line in changes.get(path, ())]
    missed = [f"{path}:{line}" for path, line, covered in sorted(executable) if not covered]
    total = len(executable)
    covered = total - len(missed)
    return {"covered": covered, "total": total, "missed": missed, "passed": covered * 100 >= total * PATCH_MINIMUM}


def regressed(base, head):
    """Compare exact fractions, even when both displayed percentages round to the same value."""
    return head[0] * base[1] < base[0] * head[1]


def delta(current, previous):
    if previous is None:
        return "—"
    change = round(current * 100) - round(previous * 100)
    return f"{'+' if change > 0 else ''}{change / 100:.2f}"


def complex_functions(files, limit=LIMIT):
    return [{**fn, "path": file["path"]} for file in files
            for fn in file.get("functions") or [] if fn["complexity"] > limit]


def introduced(current, previous):
    """Match by file and name, ignoring line shifts and consuming each previous warning once."""
    remaining = [(fn["path"], fn["name"]) for fn in previous]
    new = []
    for fn in current:
        key = (fn["path"], fn["name"])
        if key in remaining:
            remaining.remove(key)
        else:
            new.append(fn)
    return new


def scan(command, cwd="."):
    try:
        output = subprocess.run([os.environ.get("KM", "km"), command, SOURCE, "--format", "json"], cwd=cwd,
                                capture_output=True, check=True, timeout=10, text=True).stdout
        return json.loads(output)
    except (OSError, subprocess.SubprocessError, ValueError):
        print(f"Kimün {command} unavailable in {cwd}", file=sys.stderr)
        return None


def health_score(cwd="."):
    report = scan("score", cwd)
    if report and report.get("files_analyzed") and isinstance(report.get("score"), (int, float)):
        return round(report["score"], 1)
    return None


def detekt(path):
    """(finding count, top rules) from a SARIF file, or None."""
    try:
        results = json.loads(Path(path).read_text(encoding="utf-8"))["runs"][0]["results"]
    except (OSError, ValueError, KeyError, IndexError, TypeError):
        return None
    counts = {}
    for result in results:
        rule = result["ruleId"].rsplit(".", 1)[-1]
        counts[rule] = counts.get(rule, 0) + 1
    top = sorted(counts.items(), key=lambda item: (-item[1], item[0]))[:5]
    return len(results), "".join(f" · {rule} {count}" for rule, count in top)


def cell(value):
    return re.sub(r"[`|\r\n]", "_", str(value))[:200]


def signed(value):
    return f"{'+' if value > 0 else ''}{value}"


def git(*args):
    return subprocess.run(["git", "-c", "core.quotePath=false", *args], capture_output=True, check=True,
                          text=True).stdout


def main():
    base = os.environ.get("QUALITY_BASE")
    settings = properties()
    minimum = {"LINE": int(settings["coverage.minimumLines"]), "BRANCH": int(settings["coverage.minimumBranches"])}
    head = coverage()
    prior = coverage(base) if base else {}
    pct = {kind: percent(*head[kind]) for kind in ("LINE", "METHOD", "BRANCH")}
    old = {kind: percent(*prior[kind]) for kind in prior}
    failures, missed = [], []

    health, old_health = health_score(), health_score(base) if base else None
    health_cell = "Unavailable" if health is None else f"{health:.1f}" + (
        f" ({signed(round(health - old_health, 1))})" if old_health is not None else "")

    comparison = "— | —"
    if base:
        ref = subprocess.run(["git", "rev-parse", "HEAD"], cwd=base, capture_output=True, check=True,
                             text=True).stdout.strip()
        changes = added_lines(git("diff", "--no-color", "--find-renames", "--unified=0", ref, "HEAD", "--", SOURCE))
        patch = patch_coverage(changes, line_hits())
        decreased = regressed(prior["LINE"], head["LINE"])
        if decreased:
            failures.append("Line coverage decreased ({}/{} → {}/{}).".format(*prior["LINE"], *head["LINE"]))
        if not patch["passed"]:
            failures.append(f"Added-line coverage is below {PATCH_MINIMUM}%.")
        missed = patch["missed"]
        added = (f"{100 * patch['covered'] / patch['total']:.1f}% ({patch['covered']}/{patch['total']}) "
                 f"{'✅' if patch['passed'] else '❌'}") if patch["total"] else "—"
        comparison = f"{old['LINE']}% {'❌' if decreased else ''}| {added}"

    def status(kind):
        return f"{minimum[kind]}% {'❌' if pct[kind] < minimum[kind] else '✅'}"

    rows = [
        "## Code quality", "",
        "| Kimün / 100 (Δ vs base) | Lines | Methods | Δ methods (pp) | Branches | Δ branches (pp) "
        "| Line minimum | Branch minimum | Base lines | Added lines |",
        "| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |",
        f"| {health_cell} | {pct['LINE']}% | {pct['METHOD']}% | {delta(pct['METHOD'], old.get('METHOD'))} "
        f"| {pct['BRANCH']}% | {delta(pct['BRANCH'], old.get('BRANCH'))} | {status('LINE')} | {status('BRANCH')} "
        f"| {comparison} |",
    ]

    findings = detekt(os.environ.get("DETEKT_SARIF", ""))
    base_findings = detekt(os.environ.get("DETEKT_BASE_SARIF", ""))
    if findings:
        change = f" ({signed(findings[0] - base_findings[0])} vs base)" if base_findings else ""
        detekt_cell = f"{findings[0]} findings{change}{findings[1]}"
    else:
        detekt_cell = "Unavailable"
    rows += ["", "### Advisory checks", "", f"- Detekt · {detekt_cell}"]

    if base:
        rows += ["", f"Pull requests need {PATCH_MINIMUM}% coverage on added executable lines "
                     "and no decrease in line coverage."]
        rows += [f"- ❌ {failure}" for failure in failures]

    files = scan("cycom")
    warnings = complex_functions(files) if isinstance(files, list) else []
    old_files = scan("cycom", base) if base else None
    new = introduced(warnings, complex_functions(old_files)) if isinstance(old_files, list) else []
    if new:
        rows += ["", f"⚠️ **{len(new)} new complexity warnings** listed first below."]
    rows += ["", "Health, complexity and Detekt are advisory. Coverage comes from the JVM tests.", "",
             "<details>", f"<summary>Cyclomatic complexity above {LIMIT} ({len(warnings)})</summary>", ""]
    if not isinstance(files, list):
        rows += ["Scan unavailable.", ""]
    if warnings:
        rows += ["| Score | File and line | Function |", "| ---: | --- | --- |"]
    for fn in new:
        print(f"::warning file={fn['path']},line={fn['start_line']}::"
              f"New cyclomatic complexity above {LIMIT} ({fn['complexity']})", file=sys.stderr)
    warnings.sort(key=lambda fn: (fn not in new, -fn["complexity"], fn["path"]))
    rows += [f"| {'New ' if fn in new else ''}{fn['complexity']} | `{cell(fn['path'])}:{fn['start_line']}` "
             f"| `{cell(fn['name'])}` |" for fn in warnings]
    rows += ["", "</details>", "", "<details>", "<summary>Detailed coverage</summary>", "",
             "| Metric | Covered | Coverage | Minimum |", "| --- | ---: | ---: | ---: |"]
    for kind, label in (("LINE", "lines"), ("METHOD", "methods"), ("BRANCH", "branches"), ("INSTRUCTION", "instructions")):
        covered, total = head[kind]
        rows.append(f"| {label} | {covered}/{total} | {percent(covered, total)}% | "
                    f"{status(kind) if kind in minimum else '—'} |")
    if missed:
        rows += ["", "Uncovered added lines (up to 50)", ""] + [f"- `{cell(line)}`" for line in missed[:50]]
    rows += ["", "</details>"]

    markdown = "\n".join(rows)
    print(markdown)
    if output := os.environ.get("GITHUB_OUTPUT"):
        delimiter = uuid.uuid4()
        with open(output, "a", encoding="utf-8") as file:
            file.write(f"report<<{delimiter}\n{markdown}\n{delimiter}\n")
    for failure in failures:
        print(failure, file=sys.stderr)
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
