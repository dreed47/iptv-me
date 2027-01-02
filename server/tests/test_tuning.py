import os
import sqlite3
import tempfile
import unittest

import tuning
from store import Store

DAY = 86400
NOW = 1000 * DAY


def seen(preset, feed, stops, hours=1.0, days_ago=0.0, number="7", name="A"):
    return {"number": number, "name": name, "preset": preset, "feed": feed, "stops": stops, "watched": hours * 3600,
            "stopped": 0, "started": NOW - days_ago * DAY - hours * 3600}


class TuningTest(unittest.TestCase):
    def choose(self, *sessions, default="BALANCED"):
        return tuning.choose(sessions, default, NOW)

    def test_steps_go_up_from_the_normal_mode(self):
        self.assertEqual(tuning.steps("FAST"), [("FAST", 0), ("BALANCED", 0), ("SMOOTH", 0), ("SMOOTH", 1), ("SMOOTH", 2)])
        self.assertEqual(tuning.steps("SMOOTH"), [("SMOOTH", 0), ("SMOOTH", 1), ("SMOOTH", 2)])

    def test_one_stop_or_few_stops_in_much_viewing_change_nothing(self):
        self.assertEqual(self.choose(), ("BALANCED", 0))
        self.assertEqual(self.choose(seen("BALANCED", 0, 1, hours=0.1)), ("BALANCED", 0))
        self.assertEqual(self.choose(seen("BALANCED", 0, 3, hours=5)), ("BALANCED", 0))

    def test_each_step_that_stops_leads_to_the_next(self):
        sessions = [seen("BALANCED", 0, 3)]
        self.assertEqual(self.choose(*sessions), ("SMOOTH", 0))
        sessions.append(seen("SMOOTH", 0, 3))
        self.assertEqual(self.choose(*sessions), ("SMOOTH", 1))
        sessions.append(seen("SMOOTH", 1, 2))
        self.assertEqual(self.choose(*sessions), ("SMOOTH", 2))
        sessions.append(seen("SMOOTH", 2, 5))
        self.assertEqual(self.choose(*sessions), ("SMOOTH", 1))             # all of them stop: the one that stops least

    def test_a_bigger_cushion_that_stops_rules_out_the_smaller_one(self):
        self.assertEqual(self.choose(seen("SMOOTH", 0, 4)), ("SMOOTH", 1))

    def test_recent_days_count_most(self):
        old_trouble = seen("BALANCED", 0, 4, hours=2, days_ago=12)
        self.assertEqual(self.choose(old_trouble), ("SMOOTH", 0))
        self.assertEqual(self.choose(old_trouble, seen("BALANCED", 0, 0, hours=2)), ("BALANCED", 0))

    def test_normal_again_two_weeks_after_the_last_trouble(self):
        self.assertEqual(self.choose(seen("BALANCED", 0, 9, days_ago=13.9)), ("SMOOTH", 0))
        self.assertEqual(self.choose(seen("BALANCED", 0, 9, days_ago=14.1)), ("BALANCED", 0))

    def test_an_added_channel_has_no_other_feed(self):
        rows = [seen("BALANCED", 0, 3, number="feed:1"), seen("SMOOTH", 0, 3, number="feed:1")]
        self.assertEqual(tuning.learned(rows, "BALANCED", NOW)["feed:1", "A"]["feed"], 0)

    def test_only_channels_that_changed_are_listed(self):
        rows = [seen("BALANCED", 0, 3), seen("BALANCED", 0, 0, number="8", name="B")]
        self.assertEqual(tuning.learned(rows, "BALANCED", NOW), {("7", "A"): {"preset": "SMOOTH", "feed": 0, "stops": 3, "watched": 3600}})


class ViewingTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = os.path.join(tmp.name, "iptv-me.db")

    def save(self, store, number, feed=0):
        store.save_session({"id": "s" + number, "number": number, "name": "A", "preset": "BALANCED", "watched": 60, "stops": 2,
                            "stopped": 1, "feed": feed})

    def test_data_from_before_0_56_still_works(self):
        self.save(Store(self.path), "7")
        con = sqlite3.connect(self.path)
        con.execute("ALTER TABLE sessions DROP COLUMN feed")
        con.execute("ALTER TABLE channels DROP COLUMN forgotten")
        con.commit()
        con.close()
        store = Store(self.path)
        self.assertEqual([(r["number"], r["feed"], r["stops"]) for r in store.viewing(14)], [("7", 0, 2)])
        self.save(store, "8", 1)
        self.assertEqual(len(store.viewing(14)), 2)

    def test_what_was_learned_moves_with_the_channel_number(self):
        store = Store(self.path)
        self.save(store, "7")
        self.save(store, "8", 2)
        store.move_channels({"7": "8", "8": "7"})
        self.assertEqual({r["number"]: r["feed"] for r in store.viewing(14)}, {"8": 0, "7": 2})

    def test_forget_counts_only_what_comes_after(self):
        store = Store(self.path)
        self.save(store, "7")
        store.forget_viewing("7")
        self.assertEqual(store.viewing(14), [])
        store.save_session({"id": "new", "number": "7", "name": "A", "preset": "BALANCED", "watched": -1, "stops": 0, "stopped": 0,
                            "feed": 0})     # started a second from now
        self.assertEqual([r["id"] for r in store.viewing(14)], ["new"])
