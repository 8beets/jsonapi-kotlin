import json
import tempfile
import unittest
from pathlib import Path

from quality import added_lines, complex_functions, delta, detekt, introduced, patch_coverage, regressed


class QualityTest(unittest.TestCase):
    def test_diff_ignores_deletions_and_pure_renames_across_hunks_and_files(self):
        changes = added_lines("""diff --git a/a b/b
rename from a
rename to b
diff --git a/src/a.kt b/src/a.kt
+++ b/src/a.kt
@@ -1 +1 @@
@@ -5,2 +4,0 @@
@@ -8,0 +7,2 @@
diff --git a/b b/b
+++ b/b
@@ -0,0 +1 @@""")
        self.assertEqual(changes, {"src/a.kt": {1, 7, 8}, "b": {1}})

    def test_80_percent_passes_counting_only_executable_added_lines(self):
        changes = {"src/a.kt": {1, 2, 3, 4, 5, 6}}
        hits = {"src/a.kt": {1: True, 2: True, 3: True, 4: True, 5: False, 7: False}, "src/b.kt": {1: False}}
        self.assertEqual(patch_coverage(changes, hits),
                         {"covered": 4, "total": 5, "missed": ["src/a.kt:5"], "passed": True})
        hits["src/a.kt"][4] = False
        self.assertFalse(patch_coverage(changes, hits)["passed"])
        self.assertTrue(patch_coverage({}, hits)["passed"])

    def test_ratchet_detects_sub_rounding_drops_and_accepts_equal_or_better(self):
        self.assertTrue(regressed((1, 2), (50001, 100003)))
        self.assertFalse(regressed((1, 2), (2, 4)))
        self.assertFalse(regressed((1, 2), (3, 4)))

    def test_complexity_ignores_line_shifts_and_counts_duplicate_names(self):
        def scan(functions):
            return complex_functions([{"path": "a.kt", "functions": functions}], 15)
        old = scan([{"name": "a", "complexity": 16, "start_line": 1}, {"name": "b", "complexity": 15}])
        head = scan([{"name": "a", "complexity": 16, "start_line": 2}, {"name": "a", "complexity": 20},
                     {"name": "b", "complexity": 16}])
        self.assertEqual(introduced(head, old), head[1:])

    def test_coverage_changes_compare_displayed_percentages(self):
        self.assertEqual(delta(50, 0), "+50.00")
        self.assertEqual(delta(80.11, 80.12), "-0.01")
        self.assertEqual(delta(80, 80), "0.00")
        self.assertEqual(delta(80, None), "—")

    def test_detekt_summary_counts_findings_by_rule(self):
        rules = ["detekt.style.ReturnCount", "detekt.complexity.LongParameterList", "detekt.style.ReturnCount"]
        with tempfile.TemporaryDirectory() as folder:
            sarif = Path(folder, "detekt.sarif")
            sarif.write_text(json.dumps({"runs": [{"results": [{"ruleId": rule} for rule in rules]}]}))
            self.assertEqual(detekt(sarif), (3, " · ReturnCount 2 · LongParameterList 1"))
            self.assertIsNone(detekt(Path(folder, "missing.sarif")))


if __name__ == "__main__":
    unittest.main()
