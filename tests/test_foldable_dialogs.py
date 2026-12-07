"""Display metadata and native chooser regression checks without a phone/X11."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "runtime/guest"))
sys.path.insert(0, str(ROOT / "tools/runtime"))
import codex_foldable
import codex_native_dialogs as dialogs


def layout(**insets):
    return {"schema": codex_foldable.SCHEMA, "foldable": True,
            "insets": dict.fromkeys(("left", "top", "right", "bottom"), 0) | insets}


class DisplayMetadataTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.file = Path(temporary.name) / "layout.json"
        environment = patch.dict(os.environ, {"CODEX_DISPLAY_STATE": str(self.file)})
        environment.start()
        self.addCleanup(environment.stop)

    def write(self, value):
        self.file.write_text(json.dumps(value), encoding="utf-8")

    def test_missing_or_unconfigured_host_keeps_ordinary_behavior(self):
        self.assertIsNone(codex_foldable.read_layout())
        with patch.dict(os.environ, {"CODEX_DISPLAY_STATE": ""}):
            self.assertIsNone(codex_foldable.read_layout())

    def test_positive_capability_has_no_model_or_client_version_requirement(self):
        value = layout(left=142, bottom=64)
        value["unrelated"] = "ignored"
        self.write(value)
        self.assertEqual(codex_foldable.read_layout(), layout(left=142, bottom=64))

    def test_device_specific_profile_requires_an_explicit_boolean(self):
        baseline = layout(left=142)
        xiaomi = baseline | {"xiaomi18Fold": True}
        self.write(xiaomi)
        self.assertEqual(codex_foldable.read_layout(), xiaomi)
        for value in (False, None, "true", 1, []):
            with self.subTest(value=value):
                self.write(baseline | {"xiaomi18Fold": value})
                self.assertEqual(codex_foldable.read_layout(), baseline)

    def test_false_unknown_or_malformed_profiles_are_inactive(self):
        for value in [None, [], {}, layout() | {"foldable": False},
                      layout() | {"foldable": 1}, layout() | {"schema": "unknown"}]:
            with self.subTest(value=value):
                self.write(value)
                self.assertIsNone(codex_foldable.read_layout())
        for content in ["{", "x" * 4097]:
            self.file.write_text(content, encoding="utf-8")
            self.assertIsNone(codex_foldable.read_layout())

    def test_insets_reject_invalid_values_and_fill_missing_edges(self):
        for inset in [-1, 4097, True, 2.5, "100"]:
            with self.subTest(inset=inset):
                self.write(layout(left=inset))
                self.assertIsNone(codex_foldable.read_layout())
        self.write({"schema": codex_foldable.SCHEMA, "foldable": True, "insets": {"left": 40}})
        self.assertEqual(codex_foldable.read_layout(), layout(left=40))

    def test_enabled_cli_matches_launch_profile(self):
        command = [sys.executable, "-B", str(ROOT / "runtime/guest/codex_foldable.py"), "--enabled"]
        self.assertEqual(subprocess.run(command, capture_output=True).returncode, 1)
        self.write(layout())
        self.assertEqual(subprocess.run(command, capture_output=True).returncode, 0)


class NativeChooserTests(unittest.TestCase):
    def setUp(self):
        self.properties = Mock()
        self.properties.property.return_value = [2, 2, 22, 2]
        self.properties.is_maximized.return_value = False
        self.properties.is_chooser.return_value = True
        self.listing = "0x001 0 123 host Select Project Root\n0x002 0 999 host Open\n"

    def run_watch(self, profiles, screens):
        iterations = len(profiles)
        self.properties.screen_size.side_effect = screens
        with patch.object(dialogs, "read_layout", side_effect=profiles), \
                patch.object(dialogs.os, "kill", side_effect=[None] * iterations + [ProcessLookupError]), \
                patch.object(dialogs.time, "sleep"), \
                patch.object(dialogs, "command", return_value=subprocess.CompletedProcess([], 0, self.listing, "")) as command:
            dialogs.watch_windows(123, self.properties)
        return [call.args for call in command.call_args_list]

    def test_ordinary_window_is_maximized_once(self):
        calls = self.run_watch([None, None], [])
        self.assertEqual([call for call in calls if "-b" in call],
                         [("wmctrl", "-i", "-r", "0x001", "-b", "add,maximized_vert,maximized_horz")])
        self.properties.screen_size.assert_not_called()

    def test_screen_resize_adjusts_existing_chooser_and_retains_window_id(self):
        calls = self.run_watch([layout()] * 3, [(1200, 2400), (1800, 1600), (1800, 1600)])
        sizes = [call for call in calls if "-e" in call]
        self.assertEqual(sizes, [
            ("wmctrl", "-i", "-r", "0x001", "-e", "0,50,50,1096,2276"),
            ("wmctrl", "-i", "-r", "0x001", "-e", "0,50,50,1696,1476"),
        ])
        self.properties.is_chooser.assert_called_once()

    def test_inset_change_repositions_window_and_missing_update_retains_evidence(self):
        calls = self.run_watch([layout(), layout(left=142), None], [(1200, 2400)] * 3)
        sizes = [call for call in calls if "-e" in call]
        self.assertEqual(len(sizes), 2)
        self.assertEqual(sizes[1][-1], "0,142,50,1004,2276")

    def test_maximized_foldable_chooser_is_unmaximized_before_fitting(self):
        self.properties.is_maximized.return_value = True
        with patch.object(dialogs, "command", return_value=subprocess.CompletedProcess([], 0, "", "")) as command:
            self.assertTrue(dialogs.fit_fold_chooser("0x001", (1200, 2400), self.properties, layout()["insets"]))
        self.assertEqual([call.args[-2] for call in command.call_args_list], ["-b", "-e"])

    def test_command_timeouts_are_retryable_failures(self):
        with patch.object(dialogs.subprocess, "run", side_effect=subprocess.TimeoutExpired("wmctrl", 3)):
            self.assertNotEqual(dialogs.command("wmctrl", "-lp").returncode, 0)


if __name__ == "__main__":
    unittest.main()
