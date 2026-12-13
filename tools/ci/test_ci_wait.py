import sys
import unittest
from pathlib import Path

# Importable both from `unittest discover -s tools` and when run directly.
sys.path.insert(0, str(Path(__file__).resolve().parent))

from ci_wait import error_lines, pick_run  # noqa: E402

# Commits on main, oldest first; a run's head contains every commit up to itself.
HISTORY = ["c1", "c2", "c3", "c4", "c5"]


def contains(commit: str):
    return lambda head: HISTORY.index(commit) <= HISTORY.index(head)


def run(run_id: int, head: str, created: str, conclusion: str = "success", event: str = "push") -> dict:
    return {
        "databaseId": run_id,
        "headSha": head,
        "createdAt": created,
        "conclusion": conclusion,
        "status": "completed" if conclusion else "in_progress",
        "event": event,
    }


class PickRunTests(unittest.TestCase):
    def test_oldest_covering_run_wins(self):
        runs = [run(3, "c5", "2026-12-13T05:30:00Z"), run(2, "c4", "2026-12-13T05:20:00Z"), run(1, "c2", "2026-12-13T05:10:00Z")]
        self.assertEqual(pick_run(runs, contains("c3"))["databaseId"], 2)

    def test_cancelled_and_skipped_runs_do_not_count(self):
        runs = [
            run(3, "c5", "2026-12-13T05:30:00Z"),
            run(2, "c4", "2026-12-13T05:20:00Z", conclusion="cancelled"),
            run(1, "c3", "2026-12-13T05:10:00Z", conclusion="skipped"),
        ]
        self.assertEqual(pick_run(runs, contains("c3"))["databaseId"], 3)

    def test_run_in_progress_is_picked(self):
        runs = [run(2, "c4", "2026-12-13T05:20:00Z", conclusion=""), run(1, "c2", "2026-12-13T05:10:00Z")]
        picked = pick_run(runs, contains("c3"))
        self.assertEqual(picked["databaseId"], 2)
        self.assertEqual(picked["status"], "in_progress")

    def test_failed_run_still_checks_the_commit(self):
        runs = [run(2, "c5", "2026-12-13T05:20:00Z"), run(1, "c4", "2026-12-13T05:10:00Z", conclusion="failure")]
        self.assertEqual(pick_run(runs, contains("c4"))["databaseId"], 1)

    def test_pull_request_runs_are_ignored(self):
        runs = [run(1, "c5", "2026-12-13T05:10:00Z", event="pull_request")]
        self.assertIsNone(pick_run(runs, contains("c3")))

    def test_no_run_yet(self):
        runs = [run(1, "c2", "2026-12-13T05:10:00Z")]
        self.assertIsNone(pick_run(runs, contains("c4")))


class ErrorLinesTests(unittest.TestCase):
    def test_prefixes_are_stripped_and_duplicates_dropped(self):
        log = "\n".join(
            [
                "Checks\tSwift packages (Linux)\t2026-12-13T05:21:07.1234567Z Compiling RemoteCore Command.swift",
                "Checks\tSwift packages (Linux)\t2026-12-13T05:21:09.0000000Z /work/ios/A.swift:3:7: error: cannot find 'x'",
                "Checks\tSwift packages (Linux)\t2026-12-13T05:21:09.5000000Z /work/ios/A.swift:3:7: error: cannot find 'x'",
                "Checks\tSwift packages (Linux)\t2026-12-13T05:21:10.0000000Z ::error::RemoteCore tests failed",
            ]
        )
        self.assertEqual(
            error_lines(log),
            ["/work/ios/A.swift:3:7: error: cannot find 'x'", "::error::RemoteCore tests failed"],
        )

    def test_long_output_is_truncated(self):
        log = "\n".join(f"job\tstep\t2026-12-13T05:00:00Z error: e{i}" for i in range(10))
        lines = error_lines(log, limit=3)
        self.assertEqual(lines[:3], ["error: e0", "error: e1", "error: e2"])
        self.assertEqual(lines[3], "... 7 more error line(s)")


if __name__ == "__main__":
    unittest.main()
