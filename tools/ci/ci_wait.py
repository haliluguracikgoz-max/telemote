#!/usr/bin/env python3
"""Wait for the CI run on main that checks a commit, and print its result (standard library only).

Pushes to main share one CI concurrency group (.github/workflows/ci.yml): while a run is in
progress, newer pushes collapse into one pending run, so a commit is usually checked by a run
whose head is a later commit. The run that checks a commit is the oldest run on main that was not
cancelled and whose head contains the commit. This script finds it, waits for it (it asks GitHub
once a minute, which costs no Actions minutes) and prints the result. On failure it prints the
error lines of the failed steps and the command for the full log.

Usage:
  python tools/ci/ci_wait.py              the commit at HEAD
  python tools/ci/ci_wait.py <sha>        another commit
  python tools/ci/ci_wait.py --no-wait    report the current state and exit
  python tools/ci/ci_wait.py --workflow backend.yml

Exit status: 0 green, 1 red, 2 no finished run checks the commit yet (still queued or pending,
timeout, or the commit only touched files CI ignores: docs/**, **/*.md, backend/**, design/**).
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
import time
from collections.abc import Callable, Iterable

WORKFLOW = "ci.yml"
NOT_RUN = {"cancelled", "skipped"}
_ERROR = re.compile(r"error:|::error::|✘|\bfailed\b|\bFAIL", re.IGNORECASE)
_TIMESTAMP = re.compile(r"^\d{4}-\d\d-\d\dT[\d:.]+Z ?")


def pick_run(runs: Iterable[dict], contains: Callable[[str], bool]) -> dict | None:
    """The oldest run on main that was not cancelled and whose head contains the commit."""
    candidates = [
        run
        for run in runs
        if run.get("conclusion") not in NOT_RUN
        and run.get("event") in ("push", "workflow_dispatch")
        and contains(run["headSha"])
    ]
    return min(candidates, key=lambda run: run["createdAt"], default=None)


def error_lines(log: str, limit: int = 120) -> list[str]:
    """Error lines of a `gh run view --log-failed` log, without the job/step/timestamp prefix."""
    seen: set[str] = set()
    result: list[str] = []
    for raw in log.splitlines():
        text = _TIMESTAMP.sub("", raw.split("\t")[-1]).rstrip()
        if text and _ERROR.search(text) and text not in seen:
            seen.add(text)
            result.append(text)
    if len(result) > limit:
        hidden = len(result) - limit
        result = result[:limit] + [f"... {hidden} more error line(s)"]
    return result


def _run(command: list[str]) -> subprocess.CompletedProcess[str]:
    return subprocess.run(command, capture_output=True, text=True, encoding="utf-8", errors="replace")


def _contains(head: str, sha: str) -> bool:
    if _run(["git", "cat-file", "-e", f"{head}^{{commit}}"]).returncode != 0:
        _run(["git", "fetch", "--quiet", "origin", "main"])
    return _run(["git", "merge-base", "--is-ancestor", sha, head]).returncode == 0


def _list_runs(workflow: str) -> list[dict]:
    fields = "databaseId,headSha,status,conclusion,createdAt,event,url"
    result = _run(["gh", "run", "list", "--workflow", workflow, "--branch", "main", "--limit", "30", "--json", fields])
    if result.returncode != 0:
        print(f"gh run list failed: {result.stderr.strip()}", file=sys.stderr)
        return []
    return json.loads(result.stdout or "[]")


def main(argv: list[str] | None = None) -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(errors="replace")
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("sha", nargs="?", default="HEAD", help="commit to check (default: HEAD)")
    parser.add_argument("--workflow", default=WORKFLOW, help="workflow file (default: ci.yml)")
    parser.add_argument("--timeout", type=int, default=45, help="minutes to wait (default: 45)")
    parser.add_argument("--interval", type=int, default=60, help="seconds between checks (default: 60)")
    parser.add_argument("--no-wait", action="store_true", help="report the current state and exit")
    args = parser.parse_args(argv)

    resolved = _run(["git", "rev-parse", "--verify", f"{args.sha}^{{commit}}"])
    if resolved.returncode != 0:
        print(f"unknown commit: {args.sha}", file=sys.stderr)
        return 2
    sha = resolved.stdout.strip()
    deadline = time.monotonic() + args.timeout * 60
    announced = None
    while True:
        run = pick_run(_list_runs(args.workflow), lambda head: _contains(head, sha))
        if run is not None and run["status"] == "completed":
            green = run["conclusion"] == "success"
            state = "green" if green else f"red ({run['conclusion']})"
            print(f"{args.workflow} {state} for {sha[:7]}: run {run['databaseId']} at {run['headSha'][:7]}")
            print(run["url"])
            if not green:
                log = _run(["gh", "run", "view", str(run["databaseId"]), "--log-failed"]).stdout
                print("\n".join(error_lines(log)) or "(no error lines found in the failed steps)")
                print(f"Full log: gh run view {run['databaseId']} --log-failed")
            return 0 if green else 1
        if run is not None and run["databaseId"] != announced:
            print(f"Waiting for run {run['databaseId']} ({run['status']}) at {run['headSha'][:7]}: {run['url']}")
            announced = run["databaseId"]
        if args.no_wait or time.monotonic() >= deadline:
            print(
                f"No finished {args.workflow} run checks {sha[:7]} yet: it is queued or pending behind the current "
                "run, or the commit only touched files CI ignores (docs/**, **/*.md, backend/**, design/**)."
            )
            return 2
        sys.stdout.flush()
        time.sleep(args.interval)


if __name__ == "__main__":
    sys.exit(main())
