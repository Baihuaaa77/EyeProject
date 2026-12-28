"""S1 的离线归档回归，不访问任何真人样本、手机或正式数据根。"""
import json
import tempfile
import unittest
import zipfile
from pathlib import Path

from clinical_import import PROTOCOL, commit_batch, fingerprint, sha256, stage_zip
from clinical_s1 import AXES, spct_fields, pair_rows, review, verify_countdown, legacy_index

SAMPLE = "S1-A123-0001_33cm_glasses_1777000000000"


class ArchiveTests(unittest.TestCase):
    def setUp(self):
        scope = tempfile.TemporaryDirectory()
        self.addCleanup(scope.cleanup)
        self.base = Path(scope.name)
        self.root = self.base/"archive"/"ClinicalS1"

    def create(self, batch, take=1, seal=True, subject="S1-A123-0001"):
        work = self.base/batch
        folder = work/SAMPLE
        folder.mkdir(parents=True)
        obj = dict(schema=1, protocol=PROTOCOL, subjectId=subject, sampleId=SAMPLE, glasses="glasses",
                   deviceModel="SYNTHETIC", take=take, pressedAtEpochMs=1777000000000)
        meta = folder/"dataset_meta.json"
        meta.write_text(json.dumps(obj), encoding="utf-8")
        if seal:
            (folder/"SHA256SUMS").write_text(sha256(meta)+"  dataset_meta.json\n", encoding="utf-8")
        return work

    def test_versioned_countdown(self):
        old = dict(appVersion="1.7.0", pressedHostMs=1000, startHostMs=4500)
        self.assertEqual(verify_countdown(old), 3000)
        new = dict(old, appVersion="1.7.1", countdownMs=5000, startHostMs=6500)
        self.assertEqual(verify_countdown(new), 5000)
        for wrong in (dict(new, startHostMs=4500), dict(old, countdownMs=5000), dict(old, appVersion="1.7.1")):
            with self.assertRaises(ValueError):
                verify_countdown(wrong)

    def test_repair_preserves_irregular_clock(self):
        rows = [dict(index=i+1, timestampMs=t) for i, t in enumerate((200, 238, 299, 384))]
        first = dict(videoFrameIndex=0, engineFrameIndex=1, hostTimeMs=200, ptsUs=0, sourceTimestampMs=None,
                     stage=None, exposureSec=None, exposureSource=None, exposureLocked=None, distanceCm=None)
        self.assertEqual([e["ptsUs"] for e in legacy_index(rows, [first])], [0, 38000, 99000, 184000])
        for prefix in ([], [dict(first, ptsUs=10)], [first, first]):
            with self.assertRaises(ValueError):
                legacy_index(rows, prefix)

    def test_duplicate_and_conflict(self):
        actual = commit_batch(self.create("first"), self.root, True)
        self.assertEqual(actual["imported"], [SAMPLE])
        original = fingerprint(self.root/SAMPLE)
        self.assertEqual(commit_batch(self.create("copy"), self.root, True)["duplicate"], [SAMPLE])
        with self.assertRaisesRegex(ValueError, "拒绝覆盖"):
            commit_batch(self.create("conflict", take=2), self.root, True)
        self.assertEqual(fingerprint(self.root/SAMPLE), original)

    def test_partial_snapshot_never_shadows_complete(self):
        part = commit_batch(self.create("part", seal=False), self.root, True)
        self.assertFalse((self.root/SAMPLE).exists())
        self.assertEqual(part["fragments"], [SAMPLE])
        self.assertEqual(commit_batch(self.create("full"), self.root, True)["imported"], [SAMPLE])
        self.assertTrue((self.root.parent/"ClinicalS1-fragments"/SAMPLE).exists())

    def test_identity_and_test_root(self):
        with self.assertRaisesRegex(ValueError, "样本标识"):
            commit_batch(self.create("changed", subject="S1-F123-0001"), self.root, True)
        with self.assertRaisesRegex(ValueError, "模拟记录"):
            commit_batch(self.create("wrong"), self.root, False)
        self.assertFalse(self.root.exists())

    def test_tamper(self):
        work = self.create("corrupt")
        (work/SAMPLE/"dataset_meta.json").write_bytes(b"{}")
        with self.assertRaisesRegex(ValueError, "摘要不符"):
            commit_batch(work, self.root, True)
        self.assertFalse(self.root.exists())

    def test_zip_inputs(self):
        for odd in ("../escape", f"{SAMPLE}/../escape", "C:\\escape", f"{SAMPLE}/debug.log"):
            sample = self.base/"invalid.zip"
            with zipfile.ZipFile(sample, "w") as zipout:
                zipout.writestr(odd, "a")
            with self.assertRaises(ValueError):
                stage_zip(sample, self.base/"queue")
        self.assertFalse((self.base/"escape").exists())


class PairTests(unittest.TestCase):
    @staticmethod
    def item(take, usable, identifier):
        return dict(complete=True, archive="COMPLETE", subjectId="S1-A123-0001", glasses="glasses",
                    sampleId=identifier, reason="OK" if usable else "NO_VERIFIED_PEAK", take=take, usable=usable,
                    **{name: float(take) for name in AXES.values()})

    def test_reference(self):
        entry = dict(status="RECORDED", horizontal="外", horizontalPrism=12.5, vertical="0", verticalPrism=0)
        fields = spct_fields({"spct": entry})
        a = dict(self.item(1, False, "A"), **fields)
        b = dict(self.item(2, True, "B"), **fields)
        pair, = pair_rows([a, b])
        self.assertEqual((pair["spctHPrism"], pair["spctVPrism"]), (12.5, 0))
        self.assertFalse(pair["bothUsable"])
        self.assertEqual(pair_rows([a, dict(b, spctVPrism=3)])[0]["spctStatus"], "CONFLICT")
        self.assertEqual(spct_fields({})["spctStatus"], "NOT_RECORDED")
        self.assertEqual(spct_fields({"spct": dict(entry, vertical="未测")})["spctStatus"], "INVALID")
        skipped = dict(status="SKIPPED", horizontal="未测", horizontalPrism=None, vertical="未测", verticalPrism=None)
        self.assertEqual(spct_fields({"spct": skipped})["spctStatus"], "SKIPPED")
        self.assertIsNone(spct_fields({"spct": skipped})["spctHPrism"])

    def test_first_refusal_stays_first(self):
        a, b = self.item(1, False, "A"), self.item(2, True, "B")
        pair, = pair_rows([b, a, dict(a, complete=False, archive="INCOMPLETE")])
        self.assertTrue(pair["completePair"])
        self.assertEqual((pair["sample1"], pair["sample2"], pair["attempts"]), ("A", "B", 3))
        self.assertFalse(pair["bothUsable"])
        self.assertIsNone(pair["absDiff_vdePrism"])

    def test_pair_conflict(self):
        a, b = self.item(1, True, "A"), self.item(2, True, "B")
        self.assertEqual(pair_rows([a, b])[0]["absDiff_vdePrism"], 1)
        for extra in (dict(a, sampleId="C"), dict(b, glasses="bare")):
            pair, = pair_rows([a, b, extra])
            self.assertTrue(pair["conflict"])
            self.assertFalse(pair["bothUsable"])

    def test_missing_clock_is_a_device_issue(self):
        prediction = dict(plan={"dual": False}, shownChips=64, shownUpper=32, shownLower=0,
                          eight=dict(durationMs=8000, stable=False, full=None,
                                     reason="FEW_CHIPS", warnings=[], jointFrames=0, halfGap=None))
        row = dict(shownChips=64, brightChips=32, alignedFrames=0)
        review(row, {}, prediction)
        self.assertEqual(row["reason"], "CAMERA_CLOCK_UNALIGNED")
        self.assertEqual(row["technicalReason"], "FEW_CHIPS")
        self.assertFalse(row["usable"])

    def test_failed_display_blocks_numeric_output(self):
        prediction = dict(plan={"dual": False}, shownChips=63, shownUpper=32, shownLower=0,
                          eight=dict(durationMs=8000, stable=True, full=dict(h=1, c=2, v=3),
                                     reason="OK", warnings=[], jointFrames=30, halfGap=0.1))
        row = dict(shownChips=63, brightChips=32)
        review(row, {}, prediction)
        self.assertEqual(row["reason"], "INCOMPLETE_DISPLAY")
        self.assertFalse(row["usable"])
        self.assertIsNone(row["vdePrism"])


if __name__ == "__main__":
    unittest.main()
