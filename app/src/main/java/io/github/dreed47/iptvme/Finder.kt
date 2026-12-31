package io.github.dreed47.iptvme

import org.json.JSONException
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors

const val SERVER_PORT = 5110
private const val KNOCK_MS = 500

/** An IPTV Me server that answered, and the names of its profiles, which tell two servers apart. */
data class Found(val address: String, val people: List<String>) {
    val label get() = address.removePrefix("http://").removeSuffix(":$SERVER_PORT") + if (people.isEmpty()) "" else ": " + people.joinToString()
}

/** Every address that shares the first three numbers with one of [own]. That covers a normal home network. */
fun neighbors(own: List<String>): List<String> =
    own.map { it.substringBeforeLast('.') }.distinct().flatMap { start -> (1..254).map { "$start.$it" } }

/** This TV's addresses on the home network. A VPN is not one. */
fun ownAddresses(): List<String> = try {
    NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
        .flatMap { it.inetAddresses.toList() }
        .filter { it is Inet4Address && it.isSiteLocalAddress }
        .mapNotNull { it.hostAddress }
} catch (e: IOException) {
    emptyList()
}

/** Asks one address whether IPTV Me runs there. */
private fun ask(host: String): Found? = try {
    Socket().use { it.connect(InetSocketAddress(host, SERVER_PORT), KNOCK_MS) }
    val address = "http://$host:$SERVER_PORT"
    Found(address, parsePeople(Server(address).people()).all.map { it.name })
} catch (e: IOException) {
    null
} catch (e: JSONException) {
    null
}

/** Blocking: call off the main thread. Takes a few seconds, because most addresses never answer. */
fun findServers(hosts: List<String>, ask: (String) -> Found? = ::ask): List<Found> {
    if (hosts.isEmpty()) return emptyList()
    val pool = Executors.newFixedThreadPool(64)
    try {
        return pool.invokeAll(hosts.map { Callable { ask(it) } }).mapNotNull { it.get() }
    } finally {
        pool.shutdownNow()
    }
}
