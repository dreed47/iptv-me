"""The home screen icon files are served and match the web manifest."""
import json
import os
import re
import unittest

STATIC = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "static")


class Icons(unittest.TestCase):
    def test_every_linked_file_exists(self):
        linked = []
        for name in ("home.html", "index.html", "watch.html"):
            with open(os.path.join(STATIC, name)) as page:
                linked += re.findall(r'(?:href|src)="/static/([^"?]+)', page.read())
        with open(os.path.join(STATIC, "site.webmanifest")) as manifest:
            linked += [icon["src"].split("?")[0].removeprefix("/static/") for icon in json.load(manifest)["icons"]]
        self.assertGreaterEqual(len(linked), 7)
        for name in linked:
            self.assertTrue(os.path.isfile(os.path.join(STATIC, name)), name)


if __name__ == "__main__":
    unittest.main()
