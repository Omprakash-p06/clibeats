import datetime as dt
import tempfile
import unittest
from pathlib import Path

import activity


class ActivityTest(unittest.TestCase):
    def test_only_yesterday_above_threshold(self):
        with tempfile.TemporaryDirectory() as folder:
            activity.DB = Path(folder) / "counts.sqlite"
            today = dt.date(2026, 12, 31)
            tomorrow = today + activity.DAY
            for _ in range(9):
                self.assertIsNone(activity.aggregate(today, True)["total"])
            self.assertIsNone(activity.aggregate(tomorrow)["total"])
            activity.aggregate(today, True)
            self.assertEqual(activity.aggregate(tomorrow), {"day": "2026-12-31", "total": 10})
            activity.aggregate(tomorrow + activity.DAY)
            self.assertIsNone(activity.aggregate(tomorrow)["total"])


if __name__ == "__main__":
    unittest.main()
