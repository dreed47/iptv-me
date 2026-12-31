"""Finds IPTV Manager on the home network, so nobody has to know its address.

A container can't hear the usual announcements on the home network, so this asks each address
near the one that the browser used, one short question.
"""
import ipaddress
import json
import socket
import threading
import urllib.request
from concurrent.futures import ThreadPoolExecutor

PORTS = (5005, 5102)            # IPTV Manager's own port, and the one in this page's example
KNOCK_SECONDS, ANSWER_SECONDS = 0.5, 4
ANSWER_MAX = 20_000             # bytes
_one_at_a_time = threading.Lock()
_direct = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def around(host):
    """The addresses near this one, or none when it isn't an address on a home network."""
    try:
        if not isinstance(host, str) or not host:
            return []
        try:
            own = ipaddress.IPv4Address(host)
        except ValueError:
            own = ipaddress.IPv4Address(socket.gethostbyname(host))
    except (OSError, ValueError, UnicodeError):
        return []
    if not own.is_private or own.is_loopback or own.is_link_local:
        return []
    return [str(a) for a in ipaddress.ip_network(f"{own}/24", strict=False).hosts()]


def is_manager(host, port):
    """Whether IPTV Manager answers here. A real HDHomeRun answers the same question in another way."""
    try:
        with socket.create_connection((host, port), KNOCK_SECONDS):
            pass
        with _direct.open(f"http://{host}:{port}/discover.json", timeout=ANSWER_SECONDS) as reply:
            answer = json.loads(reply.read(ANSWER_MAX))
        return isinstance(answer, dict) and answer.get("FirmwareName") == "hdhomerun_iptv"
    except (OSError, ValueError):
        return False


def find(host, ask=None):
    """The addresses of every IPTV Manager near this host, in order."""
    places = [(address, port) for address in around(host) for port in PORTS]
    if not places:
        return []
    with _one_at_a_time, ThreadPoolExecutor(64) as pool:
        there = pool.map(lambda place: (ask or is_manager)(*place), places)
        return [f"http://{address}:{port}" for (address, port), yes in zip(places, there) if yes]
