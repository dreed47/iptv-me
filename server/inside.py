"""A second address for IPTV Manager, used only by this server.

When both apps run on one computer, its firewall can stop this server from reaching IPTV Manager
at the address the TV uses. IPTV Manager then also gives the address it has on Docker's own network.
The TV and the pages never see that one.
"""
_known = {}         # the address the TV uses: the address this server uses


def use(address, inside):
    _known.clear()
    if address and inside:
        _known[address] = inside


def reach(url):
    """The same URL, at the address this server can reach. Any other URL stays as it is."""
    for address, inside in _known.items():
        if url == address or url.startswith(address + "/"):
            return inside + url[len(address):]
    return url
