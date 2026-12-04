"""Host-only checks of receipts from the application JNI admission path."""
from pathlib import Path
import sys
import unittest

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parents[1] /
    "shizuku-service/transport/src/main/assets/codex-executor"))
import codex_native_bootstrap as native


class InheritedStateTests(unittest.TestCase):
    context = "u:r:untrusted_app:s0:c17,c257,c512,c768"

    def status(self, seccomp=2, nnp=0):
        return {"CapInh": "0", "CapPrm": "0", "CapEff": "0", "CapAmb": "0",
                "Seccomp": str(seccomp), "Seccomp_filters": "1" if seccomp == 2 else "0",
                "NoNewPrivs": str(nnp), "TracerPid": "0"}

    def check(self, status, receipt):
        native.process_context(status, self.context, launch_origin="android-app", inherited_state=receipt)

    def test_only_matching_observations_are_accepted(self):
        for seccomp in (0, 2):
            for nnp in (0, 1):
                state = f"{seccomp}:{nnp}"
                self.check(self.status(seccomp, nnp), state)
                for receipt in ("0:0", "0:1", "2:0", "2:1"):
                    if state != receipt:
                        with self.subTest(state=state, receipt=receipt), self.assertRaises(ValueError):
                            self.check(self.status(seccomp, nnp), receipt)

    def test_missing_malformed_and_unsupported_state_never_defaults(self):
        for receipt in (None, "", "0", "0:", "2:0\n", "02:0", "2:00", "1:0", "0:2", 2):
            with self.subTest(receipt=receipt), self.assertRaises(ValueError):
                self.check(self.status(), receipt)

    def test_capabilities_and_tracer_remain_forbidden_for_every_profile(self):
        for receipt in ("0:0", "0:1", "2:0", "2:1"):
            seccomp, nnp = map(int, receipt.split(":"))
            for key in ("CapInh", "CapPrm", "CapEff", "CapAmb", "TracerPid"):
                with self.subTest(receipt=receipt, key=key), self.assertRaises(ValueError):
                    self.check({**self.status(seccomp, nnp), key: "1"}, receipt)

    def test_filter_count_must_agree_with_the_observed_mode(self):
        for receipt, count in (("0:0", "1"), ("2:0", "0"), ("0:1", "-1"), ("2:1", "-1")):
            seccomp, nnp = map(int, receipt.split(":"))
            with self.subTest(receipt=receipt, count=count), self.assertRaises(ValueError):
                self.check({**self.status(seccomp, nnp), "Seccomp_filters": count}, receipt)

    def test_runas_keeps_its_original_origin_contract(self):
        context = "u:r:runas_app:s0:c17,c257,c512,c768"
        native.process_context(self.status(0, 0), context)
        for seccomp, nnp, receipt in ((2, 0, None), (0, 1, None), (0, 0, "0:0")):
            with self.subTest(seccomp=seccomp, nnp=nnp, receipt=receipt), self.assertRaises(ValueError):
                native.process_context(self.status(seccomp, nnp), context, inherited_state=receipt)


if __name__ == "__main__":
    unittest.main(verbosity=2)
