import http.server
import json
import os
import sys
import tempfile
import threading
import unittest
from unittest import mock

from fastapi.testclient import TestClient

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import main
import nearby


class NearbyTest(unittest.TestCase):
    def test_only_a_home_network_is_searched(self):
        near = nearby.around("192.168.1.20")
        self.assertEqual((len(near), near[0], near[-1]), (254, "192.168.1.1", "192.168.1.254"))
        for host in ("127.0.0.1", "8.8.8.8", "169.254.1.1", "::1", "", None):
            self.assertEqual(nearby.around(host), [], host)

    def test_a_name_counts_when_it_leads_to_the_home_network(self):
        with mock.patch("nearby.socket.gethostbyname", return_value="10.0.0.7"):
            self.assertIn("10.0.0.1", nearby.around("server.test"))
        with mock.patch("nearby.socket.gethostbyname", side_effect=OSError):
            self.assertEqual(nearby.around("server.test"), [])

    def test_every_manager_is_found_in_order(self):
        there = {("192.168.1.9", 5102), ("192.168.1.40", 5005)}
        self.assertEqual(nearby.find("192.168.1.20", lambda *place: place in there),
                         ["http://192.168.1.9:5102", "http://192.168.1.40:5005"])

    def answer(self, body):
        class Reply(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                self.send_response(200)
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *args):
                pass
        server = http.server.HTTPServer(("127.0.0.1", 0), Reply)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        return nearby.is_manager("127.0.0.1", server.server_port)

    def test_other_devices_are_not_iptv_manager(self):
        self.assertTrue(self.answer(json.dumps({"FirmwareName": "hdhomerun_iptv"}).encode()))
        for body in (b'{"FirmwareName": "hdhomerun5_atsc"}', b"<html>", b"[]", b"\xff"):
            self.assertFalse(self.answer(body), body)

    def test_the_page_searches_the_network_it_was_opened_on(self):
        with tempfile.TemporaryDirectory() as folder:
            app = main.create_app(folder, "", fetch=lambda base: [])
            with mock.patch("nearby.is_manager", side_effect=lambda host, port: (host, port) == ("192.168.1.10", 5005)):
                http = TestClient(app, base_url="http://192.168.1.10:5110")
                self.assertEqual(http.post("/api/source/manager/find").json(), {"found": ["http://192.168.1.10:5005"], "looked": True})
                http = TestClient(app, base_url="http://localhost:5110")
                self.assertEqual(http.post("/api/source/manager/find").json(), {"found": [], "looked": False})


if __name__ == "__main__":
    unittest.main()
