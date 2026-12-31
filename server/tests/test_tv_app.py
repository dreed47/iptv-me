import os
import sys
import tempfile
import unittest

from fastapi.testclient import TestClient

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import main
from updates import Updates


class TvAppTest(unittest.TestCase):
    """/tv is the address people type on the TV to install the app."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.http = TestClient(main.create_app(self.tmp.name, "", updates=Updates(on=False, version="1.2")),
                               follow_redirects=False)

    def test_sends_the_release_that_matches_the_server(self):
        for ask in (self.http.get, self.http.head):
            reply = ask("/tv")
            self.assertEqual(reply.status_code, 302)
            self.assertEqual(reply.headers["location"],
                             "https://github.com/dreed47/iptv-me/releases/download/v1.2/iptv-me.apk")

    def test_your_own_build_comes_first(self):
        with open(os.path.join(self.tmp.name, "iptv-me.apk"), "wb") as file:
            file.write(b"app")
        reply = self.http.get("/tv")
        self.assertEqual(reply.content, b"app")
        self.assertEqual(reply.headers["content-type"], "application/vnd.android.package-archive")
        self.assertIn("iptv-me.apk", reply.headers["content-disposition"])
        self.assertEqual(self.http.head("/tv").headers["content-length"], "3")


if __name__ == "__main__":
    unittest.main()
