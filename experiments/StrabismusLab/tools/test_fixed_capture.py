"""新受试者排程与失败计数。全部使用构造条目，不接触实拍目录。"""
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

import fixed_pilot as pilot


def fixtures():
    return [dict(**row, session=f"{row['subject']}_{row['index']}", entered=True,
                 protocol="", archive="完整", replay="一致", recorded8=True,
                 stable8=True, usable=True, clear=True, suggested6=True,
                 disagreement6=False, delta68=.8, flags="", eight_h=0, eight_c=0, eight_v=0)
            for row in pilot.schedule()]


class PilotTest(unittest.TestCase):
    def test_balance(self):
        rows = list(pilot.schedule())
        self.assertEqual(len(rows), 32)
        for state in ("裸眼", "框架眼镜"):
            for index in range(1, 5):
                subset = [r for r in rows if r["index"] == index and r["glasses"] == state]
                self.assertEqual(len(subset), 4)
                self.assertEqual(sum(r["mode"] == pilot.DUAL for r in subset), 2)
                self.assertTrue(all(r["resit"] == (index == 3) for r in subset))
        for subject in pilot.IDS:
            modes = [r["mode"] for r in rows if r["subject"] == subject]
            self.assertEqual(modes[:2], modes[2:][::-1])
            self.assertEqual(len(set(modes[:2])), 2)

    def test_missing_rejected_duplicate_and_gap(self):
        rows = fixtures()
        rows[0].update(usable=False, stable8=False, disagreement6=True)
        rows[1].update(entered=False)
        rows[2].update(recorded8=False)
        rows[4]["eight_v"] = 2.01
        rows.append(rows[8].copy())
        rows[12]["glasses"] = "错误条件"
        checked = list(pilot.planned(rows))
        self.assertTrue(checked[0]["included"] and not checked[0]["passed"])
        self.assertEqual(checked[1]["result"], "未见正式记录")
        self.assertTrue(checked[2]["included"] and not checked[2]["passed"])
        self.assertEqual(checked[8]["result"], "重复占位待核")
        self.assertEqual(checked[12]["result"], "协议不匹配")
        pairs = list(pilot.pairs(checked))
        self.assertEqual(len(pairs), 16)
        self.assertFalse(pairs[0]["joint"])
        self.assertFalse(pairs[2]["joint"])
        self.assertTrue(pairs[2]["both"])
        self.assertEqual(sum(r["joint"] for r in pairs), 11)
        total = list(pilot.summary(checked, pairs))[-2:]
        self.assertEqual(sum(x["observed"] for x in total), 29)
        self.assertEqual(sum(x["inconsistent"] for x in total), 1)

    def test_shadow(self):
        w = dict(full=dict(h=1., c=2., v=3.), stable=True, halfGap=1., warnings=[], reason="STABLE",
                 commonSlots=[1, 2])
        sample = dict(plan=dict(dual=True), shownChips=64, shownUpper=16, shownLower=16,
                      suggestStopAtSix=True, shownBySix=48, stopReason="STABLE",
                      sixVsEightGap=2., six=w, eight=w.copy(), limitPrism=2.)
        self.assertTrue(pilot.values(sample)["agreement6"])
        sample["shownChips"] = 63
        self.assertTrue(pilot.values(sample)["disagreement6"])
        sample["shownChips"] = 64
        sample["eight"]["stable"] = False
        self.assertTrue(pilot.values(sample)["disagreement6"])
        self.assertEqual(pilot.diff({"stable": False}, {"stable": 0}), ".stable")
        self.assertEqual(pilot.diff([1.], [1.00001]), "")

    def test_bad_files_stay_in_audit(self):
        with TemporaryDirectory() as d:
            root = Path(d)/"src"
            p = root/"P16-N01_111"
            p.mkdir(parents=True)
            (p/"session_summary.json").write_text("{", encoding="utf-8")
            target = Path(d)/"qa"
            self.assertEqual(pilot.process(root, target), 1)
            self.assertIn("P16-N01_111", (target/"issues.csv").read_text(encoding="utf-8-sig"))
            with self.assertRaises(ValueError):
                pilot.process(root, p)
            self.assertEqual((p/"session_summary.json").read_text(encoding="utf-8"), "{")
