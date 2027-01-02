"""Finds IPTV Manager and HDHomeRun boxes on the home network, so nobody has to know an address.

A container can't hear the usual announcements on the home network, so this asks each address
near the one that the browser used, one short question.
"""
import http.client
import ipaddress
import json
import socket
import threading
import urllib.request
from concurrent.futures import ThreadPoolExecutor

PORTS = (5005, 5102)            # IPTV Manager's own port, and the one in this page's example
ANTENNA_PORTS = (80,)
MANAGER = "hdhomerun_iptv"      # IPTV Manager answers like an HDHomeRun, except for this name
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


def discover(base):
    """What the device at this address says about itself, or nothing. Any device can answer, so trust none of it."""
    try:
        with _direct.open(f"{base}/discover.json", timeout=ANSWER_SECONDS) as reply:
            answer = json.loads(reply.read(ANSWER_MAX))
        return answer if isinstance(answer, dict) else {}
    except (OSError, ValueError, http.client.HTTPException):
        return {}


def knock(host, port):
    try:
        with socket.create_connection((host, port), KNOCK_SECONDS):
            return True
    except OSError:
        return False


def is_manager(host, port):
    """Whether IPTV Manager answers here. A real HDHomeRun answers the same question in another way."""
    return knock(host, port) and discover(f"http://{host}:{port}").get("FirmwareName") == MANAGER


def tuners(base):
    """How many tuners the HDHomeRun at this address has, or None when it doesn't say."""
    count = discover(base).get("TunerCount")
    return count if type(count) is int and 0 < count < 100 else None


def antenna(host, port):
    """The HDHomeRun here, or None. Its answer also has a private key, so pass on only these three facts."""
    if not knock(host, port):
        return None
    base = f"http://{host}" if port == 80 else f"http://{host}:{port}"
    answer = discover(base)
    firmware, count = answer.get("FirmwareName"), answer.get("TunerCount")
    if not isinstance(firmware, str) or not firmware.startswith("hdhomerun") or firmware == MANAGER:
        return None
    if type(count) is not int or not 0 < count < 100:       # HDHomeRun's recorder has no tuners
        return None
    return {"address": base, "name": str(answer.get("FriendlyName") or "HDHomeRun")[:60], "tuners": count}


def _ask_all(host, ports, ask):
    """Each place near this host with its answer, in order."""
    places = [(address, port) for address in around(host) for port in ports]
    if not places:
        return []
    with _one_at_a_time, ThreadPoolExecutor(64) as pool:
        return list(zip(places, pool.map(lambda place: ask(*place), places)))


def find(host, ask=None):
    """The addresses of every IPTV Manager near this host, in order."""
    return [f"http://{address}:{port}" for (address, port), yes in _ask_all(host, PORTS, ask or is_manager) if yes]


def find_antennas(host, ask=None):
    """Every HDHomeRun near this host, in order."""
    return [box for _, box in _ask_all(host, ANTENNA_PORTS, ask or antenna) if box]
