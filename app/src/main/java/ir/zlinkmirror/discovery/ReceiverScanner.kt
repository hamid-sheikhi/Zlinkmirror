package ir.zlinkmirror.discovery

import ir.zlinkmirror.protocol.ZLinkOpcodes
import ir.zlinkmirror.util.AppLog
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

object ReceiverScanner {
    fun discover(preferredIp: String? = null, port: Int = ZLinkOpcodes.DEFAULT_PORT): String? {
        if (!preferredIp.isNullOrBlank() && probe(preferredIp, port, 400)) {
            AppLog.add("Found preferred receiver at $preferredIp:$port")
            return preferredIp
        }

        val prefixes = LinkedHashSet<String>()
        prefixes.add("192.168.43")
        for (ip in getLocalIpv4Addresses()) {
            val dot = ip.lastIndexOf('.')
            if (dot > 0) prefixes.add(ip.substring(0, dot))
        }

        val found = AtomicReference<String?>(null)
        val pool = Executors.newFixedThreadPool(24)

        for (prefix in prefixes) {
            for (host in 1..254) {
                val candidate = "$prefix.$host"
                pool.execute {
                    if (found.get() != null) return@execute
                    if (probe(candidate, port, 220)) {
                        found.compareAndSet(null, candidate)
                    }
                }
            }
        }

        pool.shutdown()
        try { pool.awaitTermination(8, TimeUnit.SECONDS) } catch (_: InterruptedException) { }
        pool.shutdownNow()

        val result = found.get()
        if (result != null) AppLog.add("Discovered ZLink5 at $result:$port")
        else AppLog.add("No receiver found on port $port")
        return result
    }

    private fun probe(ip: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(ip, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun getLocalIpv4Addresses(): List<String> {
        val list = ArrayList<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return list
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && addr.isSiteLocalAddress) {
                        addr.hostAddress?.let { list.add(it) }
                    }
                }
            }
        } catch (_: Exception) { }
        return list
    }
}