package ua.olex.pc.relay

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import org.json.JSONObject

/** One fixed Windows endpoint. Only the paired phone on the LAN can change it. Never resolve a DNS name. */
data class Target private constructor(val host: String, val fingerprint: String) {
    fun encode(): String = JSONObject().put("host", host).put("port", PC_PORT).put("fingerprint", fingerprint).toString()

    fun connect(): Socket {
        val address = InetAddress.getByAddress(host.split('.').map { it.toInt().toByte() }.toByteArray())
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(address, PC_PORT), 2500)
            return socket
        } catch (e: Exception) {
            socket.close()
            throw e
        }
    }

    companion object {
        private const val PC_PORT = 47600
        fun parse(json: String): Target? = runCatching {
            val j = JSONObject(json)
            val host = j.getString("host")
            val fp = j.getString("fingerprint")
            require(j.getInt("port") == PC_PORT && fp.matches(Regex("[a-f0-9]{64}")))
            require(Networks.isPrivate(host) && Api.isIpv4(host))
            require(host.split('.').all { it.toInt().toString() == it } && host.substringAfterLast('.').toInt() in 1..254)
            Target(host, fp)
        }.getOrNull()
    }
}
