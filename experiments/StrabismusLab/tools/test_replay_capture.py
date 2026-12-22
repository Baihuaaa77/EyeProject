"""按实际帧前缀复算，无需原片。"""
import base64
import unittest
from replay_adaptive import compute, replay
from audit_spatial_capture import P0


def demo(no_right=False):
    frames, decisions = [], []
    def patch(lit):
        p = bytearray([64]*1089)
        p[544] = 114 if lit else 78
        return dict(profile=base64.b64encode(p).decode(), clipped=0)
    schedule = [2, 4]
    on = 0
    for k, b in enumerate(P0):
        if k in (16, 32, 48):
            known = {str(slot): [36, 0] for slot in schedule
                     if len([f for f in frames if f["slot"] == slot and k-32 <= f["chip"] < k]) >= 2}
            reason = "both_eyes"
            if no_right:
                if k == 16:
                    schedule, on, reason = [7, 8, 2, 4], 0, "add_upper"
                if k == 32:
                    schedule, on, reason = [3, 1, 5, 6, 7, 8, 2, 4], 0, "add_remaining"
                if k == 48:
                    reason = "full_set"
            support = sorted(int(s) for s in known)
            decisions.append(dict(elapsedMs=k*125, fromChip=k, segment=1, frameCount=k,
                                  leftScores=known, rightScores={} if no_right else known,
                                  leftSupport=support, rightSupport=[] if no_right else support,
                                  reason=reason, schedule=schedule))
        slot = schedule[on % len(schedule)] if b == '1' else 0
        on += int(b)
        frame = dict(stage="formal", chip=k, slot=slot, left=patch(slot), hostMs=k*125)
        if not no_right:
            frame.update(right=patch(slot), range=dict(state="stable", segment=1))
        frames.append(frame)
    return dict(version="capture-q2", decisions=decisions, frames=frames)


class ReplayTests(unittest.TestCase):
    def test_steady_and_missing(self):
        for absent in [True, False]:
            self.assertEqual(replay(demo(absent))["issues"], [])

    def test_first_decision_no_future(self):
        data = demo()
        row = replay(data)["checkpoints"][0]
        for frame in data["frames"][16:]:
            del frame["right"]
        self.assertEqual(row, replay(data)["checkpoints"][0])
        self.assertTrue(replay(data)["issues"])

    def test_saturation_competition_and_expiry(self):
        frames = demo()["frames"][:16]
        self.assertFalse(compute(frames, "left", 1, 48)["support"])
        self.assertFalse(compute(frames, "right", 2, 16)["support"])
        for f in frames:
            f["left"]["clipped"] = 51
            if f["slot"]:
                p = bytearray(base64.b64decode(f["right"]["profile"]))
                p[554] = 110
                f["right"]["profile"] = base64.b64encode(p).decode()
        self.assertFalse(compute(frames, "left", 1, 16)["support"])
        self.assertFalse(compute(frames, "right", 1, 16)["support"])

    def test_blink_at_check(self):
        data = demo()
        data["frames"][15]["range"]["state"] = "missing"
        self.assertFalse(replay(data)["issues"])
        for f in data["frames"][12:15]:
            f["range"]["state"] = "missing"
        self.assertTrue(replay(data)["checkpoints"][0]["rangeRequiresExpansion"])
        self.assertTrue(replay(data)["issues"])

    def test_invalid_frame_count(self):
        data = demo()
        data["decisions"][1]["frameCount"] = -1
        with self.assertRaises(ValueError):
            replay(data)


if __name__ == "__main__":
    unittest.main()
