"""Offline regression checks for Android frame and timing counters."""
import unittest

from navigation_perf import transition


class TimingTest(unittest.TestCase):
    def test_columns_and_repeat_frames(self):
        for modern in (False, True):
            with self.subTest(modern=modern):
                prefix = "Flags," + ("FrameTimelineVsyncId," if modern else "")
                header = prefix + "IntendedVsync,DrawStart,SyncQueued,FrameCompleted,"
                row = "0," + ("42," if modern else "")
                before = ("Stats since: 1ns\nTotal frames rendered: 1\nJanky frames: 0\n"
                          + header + "\n" + row + "10000,10100,10200,10300,\n")
                after = (before.replace("rendered: 1", "rendered: 3").replace("frames: 0", "frames: 1")
                         + row + "10000000,11000000,13000000,18000000,\n"
                         + row + "27000000,28000000,29000000,51000000,\n")
                self.assertEqual(transition(before, after),
                                 dict(frames=2, late=1, timed=2, first_ms=8, last_ms=41, draw_ms=3))
                with self.assertRaises(AssertionError):
                    transition(before, after.replace("since: 1", "since: 2"))
