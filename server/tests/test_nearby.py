import http.server
import json
import os
import socket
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

    def answer(self, body, ask=nearby.is_manager):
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
        self.base = f"http://127.0.0.1:{server.server_port}"
        return ask("127.0.0.1", server.server_port)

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

    def test_an_antenna_box_is_found_without_its_private_key(self):
        box = {"FriendlyName": "HDHomeRun FLEX", "FirmwareName": "hdhomerun5_atsc", "TunerCount": 4, "DeviceID": "SECRET1", "DeviceAuth": "SECRET2"}
        self.assertEqual(self.answer(json.dumps(box).encode(), nearby.antenna), {"address": self.base, "name": "HDHomeRun FLEX", "tuners": 4})
        self.assertEqual(nearby.tuners(self.base), 4)

    def test_other_devices_are_not_an_antenna(self):
        for answer in ({"FirmwareName": "hdhomerun_iptv", "TunerCount": 2}, {"FirmwareName": "hdhomerun_dvr"}, {"FirmwareName": 5, "TunerCount": 2},
                       {"FirmwareName": "hdhomerun5_atsc", "TunerCount": "4"}, {"TunerCount": 2}, []):
            self.assertIsNone(self.answer(json.dumps(answer).encode(), nearby.antenna), answer)
        self.assertIsNone(self.answer(b"<html>", nearby.antenna))
        self.assertIsNone(nearby.tuners(self.base))

    def test_a_device_that_does_not_speak_http_is_skipped(self):
        with socket.create_server(("127.0.0.1", 0)) as server:
            def talk():
                with server.accept()[0] as line:
                    line.recv(1000)
                    line.sendall(b"220 printer ready\r\n\r\n")
            threading.Thread(target=talk, daemon=True).start()
            self.assertEqual(nearby.discover(f"http://127.0.0.1:{server.getsockname()[1]}"), {})

    def test_the_page_finds_every_antenna_box(self):
        def box(host, port):
            return {"address": f"http://{host}", "name": "HDHomeRun", "tuners": 2} if host in ("192.168.1.11", "192.168.1.60") and port == 80 else None
        with tempfile.TemporaryDirectory() as folder, mock.patch("nearby.antenna", side_effect=box):
            app = main.create_app(folder, "", fetch=lambda base: [])
            found = TestClient(app, base_url="http://192.168.1.10:5110").post("/api/source/antenna/find").json()
            self.assertEqual(([b["address"] for b in found["found"]], found["looked"]), (["http://192.168.1.11", "http://192.168.1.60"], True))
            found = TestClient(app, base_url="http://localhost:5110").post("/api/source/antenna/find").json()
            self.assertEqual(found, {"found": [], "looked": False})


if __name__ == "__main__":
    unittest.main()
