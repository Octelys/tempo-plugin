#!/usr/bin/env python3
"""Turns JUnit XML reports into a Markdown summary for the GitHub Actions job page.

Usage: junit-summary.py <report.xml>... >> "$GITHUB_STEP_SUMMARY"

Lists every suite with its counts, every Gherkin scenario (suites named after a feature), and the
message of every failure. Standard library only, so it runs on any runner with Python 3.
"""
import html
import sys
import xml.etree.ElementTree as ElementTree

MAX_MESSAGE_LENGTH = 500


def cell(text):
    """Text safe inside a Markdown table cell."""
    return html.escape(" ".join(text.split())).replace("|", "\\|")


def outcome_of(case):
    if case.find("failure") is not None or case.find("error") is not None:
        return "❌"
    if case.find("skipped") is not None:
        return "⏭️"
    return "✅"


def failure_message(case):
    problem = case.find("failure")
    if problem is None:
        problem = case.find("error")
    text = problem.get("message") or problem.text or ""
    return text if len(text) <= MAX_MESSAGE_LENGTH else text[:MAX_MESSAGE_LENGTH] + "…"


def is_scenario_suite(name):
    """A Gherkin feature is named in plain words; a JUnit class has a dotted name without spaces."""
    return " " in name


def case_name(case):
    """An outline's example is reported as "<outline> - Examples - <example>"; keep the example."""
    return case.get("name", "?").rsplit(" - ", 1)[-1]


def main(paths):
    # Gradle writes an outline's examples to a report of their own, under the feature's name.
    suites = {}
    for path in paths:
        try:
            root = ElementTree.parse(path).getroot()
        except ElementTree.ParseError as error:
            print(f"::warning::Skipping unreadable test report {path}: {error}", file=sys.stderr)
            continue
        for suite in [root] if root.tag == "testsuite" else root.iter("testsuite"):
            cases, seconds = suites.get(suite.get("name", "?"), ([], 0.0))
            suites[suite.get("name", "?")] = (cases + suite.findall("testcase"), seconds + float(suite.get("time") or 0))

    lines = ["## Test results", "", "| Suite | Tests | ✅ | ❌ | ⏭️ | Time |", "|---|---:|---:|---:|---:|---:|"]
    totals = [0, 0, 0, 0, 0.0]
    failures = []
    scenario_suites = []
    for name, (cases, seconds) in sorted(suites.items(), key=lambda item: (not is_scenario_suite(item[0]), item[0])):
        outcomes = [outcome_of(case) for case in cases]
        counts = [len(cases), outcomes.count("✅"), outcomes.count("❌"), outcomes.count("⏭️")]
        lines.append(f"| {cell(name)} | {counts[0]} | {counts[1]} | {counts[2]} | {counts[3]} | {seconds:.1f}s |")
        totals = [a + b for a, b in zip(totals, counts + [seconds])]
        failures += [(name, case) for case, outcome in zip(cases, outcomes) if outcome == "❌"]
        if is_scenario_suite(name):
            scenario_suites.append((name, cases, outcomes))
    lines.append(f"| **Total** | **{totals[0]}** | **{totals[1]}** | **{totals[2]}** | **{totals[3]}** | {totals[4]:.1f}s |")

    if failures:
        lines += ["", "### Failures", ""]
        for suite_name, case in failures:
            lines.append(f"- **{cell(suite_name)} › {cell(case_name(case))}**: {cell(failure_message(case))}")

    for name, cases, outcomes in scenario_suites:
        lines += ["", f"### Scenarios: {cell(name)}", "", "| | Scenario |", "|---|---|"]
        lines += [f"| {outcome} | {cell(case_name(case))} |" for case, outcome in zip(cases, outcomes)]

    print("\n".join(lines))


if __name__ == "__main__":
    main(sys.argv[1:])
