"""验证游戏版排队策略，不发起网络请求或分配 Mac。"""
import unittest

from watch_game_ios import decide


class QueueTest(unittest.TestCase):
    def setUp(self):
        self.run = {"status": "in_progress", "run_attempt": 1}
        self.job = {"status": "queued", "steps": []}

    def test_queue(self):
        self.assertEqual(decide(self.run, self.job, 179, False), "wait")
        self.assertEqual(decide(self.run, self.job, 180, False), "backup")
        self.assertEqual(decide(self.run, self.job, 900, True), "wait")

    def test_started(self):
        self.job.update(steps=[{"started_at": "2026-12-29T00:00:00Z"}])
        self.assertEqual(decide(self.run, self.job, 200, False), "done")
        self.job.update(status="completed", conclusion="failure")
        self.assertEqual(decide(self.run, self.job, 960, True), "done")

    def test_capacity(self):
        self.job.update(status="completed", conclusion="cancelled")
        capacity = lambda job: True
        self.assertEqual(decide(self.run, self.job, 900, False, capacity), "backup")
        self.assertEqual(decide(self.run, self.job, 900, True, capacity), "wait")
        self.run.update(status="completed")
        self.assertEqual(decide(self.run, self.job, 930, True, capacity), "retry")
        self.assertEqual(decide(self.run, self.job, 930, True, lambda job: False), "done")
        self.run.update(run_attempt=2)
        self.assertEqual(decide(self.run, self.job, 1800, True, capacity), "done")


if __name__ == "__main__":
    unittest.main()
