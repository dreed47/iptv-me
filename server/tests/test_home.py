"""The launcher at the main address, and the settings page behind it."""
import os
import re
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import main
from fastapi.testclient import TestClient


class HomeTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True)
        self.addCleanup(self.tmp.cleanup)
        self.http = TestClient(main.create_app(self.tmp.name, "", fetch=lambda base: []))
        self.home = self.http.get("/")

    def test_every_button_opens_a_page(self):
        self.assertEqual(self.home.status_code, 200)
        self.assertEqual(self.home.headers["cache-control"], "no-cache")
        links = re.findall(r'<a [^>]*href="([^"]+)"', self.home.text)
        self.assertEqual(links, ["/watch", "/settings#cast", "/settings#profiles"])
        settings = self.http.get("/settings").text
        for link in links:
            page, _, tab = link.partition("#")
            self.assertEqual(self.http.get(page).status_code, 200, link)
            if tab:
                self.assertIn(f'id="{tab}-page"', settings)

    def test_old_addresses_of_the_settings_page_still_work(self):
        tabs = re.findall(r'role="tab" id="tab-(\w+)"', self.http.get("/settings").text)
        self.assertEqual(re.search(r"/\^#\(([\w|]+)\)", self.home.text)[1].split("|"), tabs)

    def test_the_other_pages_lead_back(self):
        self.assertIn('href="/"', self.http.get("/settings").text)
        self.assertIn('id="launcher" href="/" hidden', self.http.get("/watch").text)

    def test_the_home_screen_icon_opens_it(self):
        self.assertIn("site.webmanifest", self.home.text)
        self.assertEqual(self.http.get("/static/site.webmanifest").json()["start_url"], "/")

    def test_the_tip_waits_for_a_phone(self):
        self.assertIn('<div id="tip" hidden>', self.home.text)
        self.assertIn("Add to Home Screen", self.home.text)

    def test_the_server_button_says_where_it_came_from(self):
        self.assertIn("/#from=${location.origin}", self.home.text)

    def test_no_server_button_without_a_server(self):
        self.assertIn('<a id="server" hidden>', self.home.text)
        self.assertEqual(self.http.get("/api/source/manager").json()["address"], "")


if __name__ == "__main__":
    unittest.main()
