import sys
import tempfile
import unittest
from pathlib import Path

# Importable both from `unittest discover -s tools` and when run directly.
sys.path.insert(0, str(Path(__file__).resolve().parent))

from changes import decide, package_graph, with_dependents  # noqa: E402

GRAPH = {
    "RemoteCore": set(),
    "Transport": {"RemoteCore"},
    "Discovery": {"RemoteCore", "Transport"},
    "Protocols": {"RemoteCore", "Transport"},
    "BackendClient": {"Transport"},
    "DesignSystem": set(),
}


class ChangesTests(unittest.TestCase):
    def test_dependents_are_transitive(self):
        self.assertEqual(
            with_dependents({"RemoteCore"}, GRAPH),
            {"RemoteCore", "Transport", "Discovery", "Protocols", "BackendClient"},
        )
        self.assertEqual(with_dependents({"Protocols"}, GRAPH), {"Protocols"})
        self.assertEqual(with_dependents({"Unknown"}, GRAPH), set())

    def test_brand_adapter_change_tests_only_protocols(self):
        out = decide(["ios/Packages/Protocols/Sources/RokuECP/RokuController.swift"], GRAPH)
        self.assertEqual(out["packages"], "Protocols")
        self.assertEqual(out["lint"], "true")
        self.assertEqual(out["generators"], "true")  # hard-coded string check scans Swift
        self.assertEqual(out["mocktvs"], "false")

    def test_fixture_change_tests_protocols_and_mocks(self):
        out = decide(["shared/protocol-fixtures/roku/device-info.xml"], GRAPH)
        self.assertEqual(out["packages"], "Protocols")
        self.assertEqual(out["mocktvs"], "true")
        self.assertEqual(out["lint"], "false")

    def test_strings_change_runs_generators_only(self):
        out = decide(["shared/i18n/features/remote.json", "ios/App/Resources/Remote.xcstrings"], GRAPH)
        self.assertEqual(out, {"generators": "true", "lint": "false", "packages": "", "mocktvs": "false"})

    def test_ci_change_runs_everything(self):
        out = decide([".github/workflows/ci.yml"], GRAPH)
        self.assertEqual(out["packages"], " ".join(sorted(GRAPH)))
        self.assertEqual(out["mocktvs"], "true")

    def test_manifest_change_counts_as_package_change(self):
        out = decide(["ios/Packages/Transport/Package.swift"], GRAPH)
        self.assertEqual(out["packages"], "BackendClient Discovery Protocols Transport")

    def test_nothing_relevant(self):
        out = decide(["ios/Telemote.xcodeproj/project.pbxproj", ""], GRAPH)
        self.assertEqual(out, {"generators": "false", "lint": "false", "packages": "", "mocktvs": "false"})

    def test_graph_is_read_from_manifests(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "A").mkdir()
            (root / "A" / "Package.swift").write_text("let p = 1\n", encoding="utf-8")
            (root / "B").mkdir()
            (root / "B" / "Package.swift").write_text(
                'dependencies: [\n    .package(path: "../A"),\n    .package( path: "../C" ),\n]\n',
                encoding="utf-8",
            )
            self.assertEqual(package_graph(root), {"A": set(), "B": {"A", "C"}})

    def test_real_repository_graph(self):
        graph = package_graph(Path(__file__).resolve().parents[2] / "ios" / "Packages")
        self.assertIn("RemoteCore", graph.get("Transport", set()))
        self.assertEqual(graph.get("RemoteCore"), set())


if __name__ == "__main__":
    unittest.main()
