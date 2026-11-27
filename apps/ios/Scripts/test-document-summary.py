"""Fail-closed regression tests for physical-device evidence validation."""
import copy
import importlib.util
import json
from pathlib import Path
import sys
import unittest
import xml.etree.ElementTree as ET

sys.dont_write_bytecode = True
spec = importlib.util.spec_from_file_location("document_summary", Path(__file__).with_name("summarize-document-device.py"))
summary = importlib.util.module_from_spec(spec)
spec.loader.exec_module(summary)
resource_spec = importlib.util.spec_from_file_location("resource_summary",Path(__file__).with_name("summarize-document-resources.py"))
resources = importlib.util.module_from_spec(resource_spec)
resource_spec.loader.exec_module(resources)


class DeviceSummaryTests(unittest.TestCase):
    def setUp(self):
        self.rows = [dict(sample="epub-long-chapter", run=run, platform="ios26.5.2-physical-release", source_bytes=123,
                          import_ms=10, open_ms=20, first_display_ms=25, thermal_state=0, low_power_mode=False,
                          peak_app_mib=50, main_gap_ms=21, navigation_ms=[12] * 10, miss_ms=5,
                          cache_hit_jump_ms=12, device_model="iPhone16,2", source_sha256="a" * 64,
                          webviews_released_after_close=True, images_released_after_close=True) for run in range(1, 4)]

    def validate(self, rows=None, succeeded=True, display=True):
        summary.validate_runs(self.rows if rows is None else rows, "epub-long-chapter", 123, 3, succeeded, display, True)

    def test_complete_capture_is_accepted(self):
        self.validate()

    def test_skip_or_failed_run_is_not_a_pass(self):
        with self.assertRaises(ValueError): self.validate(succeeded=False)
        with self.assertRaises(ValueError): self.validate(self.rows[:2])
        self.rows[2]["run"] = 2
        with self.assertRaises(ValueError): self.validate()

    def test_simulator_debug_wrong_fixture_or_unreleased_reader_is_rejected(self):
        for key, value in [("platform", "ios-simulator-release"), ("platform", "ios-physical-debug"),
                           ("source_bytes", 124), ("sample", "wrong"), ("webviews_released_after_close", False),
                           ("webviews_released_after_close", "true"), ("run", True)]:
            rows = copy.deepcopy(self.rows);rows[0][key] = value
            with self.subTest(key=key, value=value), self.assertRaises(ValueError): self.validate(rows)

    def test_invalid_numbers_and_incomplete_navigation_are_rejected(self):
        for value in [float("nan"), float("inf"), -1, True]:
            rows = copy.deepcopy(self.rows);rows[0]["peak_app_mib"] = value
            with self.subTest(value=value), self.assertRaises(ValueError): self.validate(rows)
        self.rows[0]["navigation_ms"] = [10] * 9
        with self.assertRaises(ValueError): self.validate()

    def test_display_capture_is_never_inferred_from_renderer_ready(self):
        for row in self.rows: del row["first_display_ms"]
        with self.assertRaises(ValueError): self.validate()
        self.validate(display=False)  # Historical reports retain their real scope.

    def test_impossible_display_order_and_missing_environment_are_rejected(self):
        for key, value in [("first_display_ms", 19), ("thermal_state", 4), ("thermal_state", True), ("low_power_mode", 0)]:
            rows = copy.deepcopy(self.rows);rows[0][key] = value
            with self.subTest(key=key), self.assertRaises(ValueError): self.validate(rows)

    def test_hash_is_not_inferred_from_file_size(self):
        summary.validate_runs(self.rows,"epub-long-chapter",123,3,True,expected_hash="a" * 64)
        self.rows[0]["source_sha256"] = "b" * 64
        with self.assertRaises(ValueError):
            summary.validate_runs(self.rows,"epub-long-chapter",123,3,True,expected_hash="a" * 64)

    def test_fixed_device_guard_checks_every_run_and_prefix_limit(self):
        budget = json.loads(Path(__file__).with_name("document-device-budget.json").read_text())
        def validate(rows): summary.validate_runs(rows,"epub-long-chapter",123,3,True,True,True,"a" * 64,budget)
        validate(self.rows)
        for key, value in [("device_model","iPhone-other"), ("thermal_state",2), ("low_power_mode",True),
                           ("peak_app_mib",257), ("first_display_ms",5001), ("cache_hit_jump_ms",501),
                           ("navigation_ms",[12] * 9+[1501])]:
            rows = copy.deepcopy(self.rows);rows[2][key] = value
            with self.subTest(key=key), self.assertRaises(ValueError): validate(rows)


class ResourceSummaryTests(unittest.TestCase):
    def sample(self):
        return ET.fromstring('''<root><schema name="activity-monitor-process-live">
          <col><mnemonic>start</mnemonic></col><col><mnemonic>process</mnemonic></col>
          <col><mnemonic>responsible-process</mnemonic></col><col><mnemonic>memory-physical-footprint</mnemonic></col></schema>
          <row><start-time id="time">0</start-time><process id="app" fmt="XLibReader (10)"><pid>10</pid></process><sentinel/><size-in-bytes>1048576</size-in-bytes></row>
          <row><start-time ref="time"/><process fmt="com.apple.WebKit.WebContent (11)"><pid>11</pid></process><process ref="app"/><size-in-bytes>2097152</size-in-bytes></row>
          <row><start-time ref="time"/><process fmt="com.apple.WebKit.WebContent (12)"><pid>12</pid></process><sentinel/><size-in-bytes>4194304</size-in-bytes></row>
        </root>''')

    def test_resolves_references_and_excludes_unrelated_webkit(self):
        result = resources.summarize(self.sample())
        self.assertEqual(result["peaks_mib"],dict(app=1,web_content=2,sum_of_attributed_footprints=3))
        self.assertEqual([row["pid"] for row in result["processes"]],[10,11])

    def test_explicit_host_pid_can_add_otherwise_unattributed_child(self):
        result = resources.summarize(self.sample(),known_webkit_pids={12})
        self.assertEqual(result["peaks_mib"]["sum_of_attributed_footprints"],7)

    def test_unknown_references_and_missing_schema_fail(self):
        root = self.sample();root.find("row/start-time").set("ref","missing")
        with self.assertRaises(ValueError): resources.summarize(root)
        with self.assertRaises(ValueError): resources.summarize(ET.fromstring("<root/>"))


if __name__ == "__main__":
    unittest.main()
