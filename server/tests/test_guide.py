import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from guide import ABOUT_CHARACTERS, moment, parse_guide

NOW = moment("20261227180000 +0000")


def show(start, stop, title, more=""):
    return f'<programme channel="a" start="{start}" stop="{stop}"><title>{title}</title>{more}</programme>'


def tv(*shows):
    return ('<tv><channel id="a"><display-name>9 FOX</display-name><lcn>9</lcn><lcn>109</lcn></channel>'
            '<channel id="b"><display-name>3 CBS</display-name></channel>' + "".join(shows) + "</tv>")


class GuideTest(unittest.TestCase):
    def test_times_use_their_own_zone(self):
        self.assertEqual(moment("20261227130000 -0500"), NOW)
        self.assertEqual(moment("20261227180000"), NOW)
        for bad in (None, "", "soon", "20261227"):
            self.assertIsNone(moment(bad), bad)

    def test_shows_are_sorted_cut_to_the_window_and_never_overlap(self):
        got = parse_guide(tv(
            show("20261227190000", "20261227200000", "Second", "<sub-title>Part  1</sub-title><desc>A story.</desc>"),
            show("20261227170000", "20261227191500", "First"),
            show("20261227160000", "20261227170000", "Over"),
            show("20261230190000", "20261230200000", "Too far off"),
            show("20261227210000", "soon", "Bad time")), NOW)
        self.assertEqual(set(got), {"9", "109"})
        self.assertEqual([s["title"] for s in got["9"]], ["First", "Second"])
        self.assertEqual(got["9"][1], {"start": got["9"][0]["end"], "end": NOW + 7200, "title": "Second",
                                       "episode": "Part 1", "about": "A story."})

    def test_a_channel_that_only_repeats_its_name_has_no_listings(self):
        self.assertEqual(parse_guide(tv(show("20261227170000", "20261227190000", "9 FOX")), NOW), {})

    def test_long_descriptions_end_at_a_word(self):
        got = parse_guide(tv(show("20261227170000", "20261227190000", "A", f"<desc>{'word ' * 200}</desc>")), NOW)["9"][0]["about"]
        self.assertTrue(got.endswith("word\u2026"))
        self.assertLessEqual(len(got), ABOUT_CHARACTERS + 1)


if __name__ == "__main__":
    unittest.main()
