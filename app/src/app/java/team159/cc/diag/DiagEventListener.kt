package team159.cc.diag

import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy

/**
 * OkHttp EventListener that logs DNS/TCP/TLS/handshake timing into TestService.
 * One instance per call, created via factory { DiagEventListener { connectionId } }.
 */
class DiagEventListener(private val getConnId: () -> String) : EventListener() {

    private var dnsStart = 0L
    private var tcpStart = 0L
    private var tlsStart = 0L
    private var reqStart = 0L

    override fun dnsStart(call: Call, domainName: String) {
        dnsStart = System.currentTimeMillis()
        TestService.log("dns_start", mapOf("conn_id" to getConnId(), "domain" to domainName))
    }

    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
        val ms = if (dnsStart > 0) System.currentTimeMillis() - dnsStart else -1L
        TestService.log("dns_end", mapOf(
            "conn_id" to getConnId(), "domain" to domainName,
            "ms" to ms, "addrs" to inetAddressList.size
        ))
        dnsStart = 0L
    }

    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        tcpStart = System.currentTimeMillis()
        TestService.log("tcp_connect_start", mapOf(
            "conn_id" to getConnId(), "addr" to inetSocketAddress.toString()
        ))
    }

    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
        val ms = if (tcpStart > 0) System.currentTimeMillis() - tcpStart else -1L
        TestService.log("tcp_connect_end", mapOf(
            "conn_id" to getConnId(), "ms" to ms,
            "addr" to inetSocketAddress.toString(), "protocol" to (protocol?.toString() ?: "null")
        ))
        tcpStart = 0L
    }

    override fun connectFailed(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?, ioe: IOException) {
        val ms = if (tcpStart > 0) System.currentTimeMillis() - tcpStart else -1L
        TestService.log("tcp_connect_failed", mapOf(
            "conn_id" to getConnId(), "ms" to ms,
            "addr" to inetSocketAddress.toString(),
            "error" to ioe.javaClass.simpleName, "message" to (ioe.message ?: "")
        ))
        tcpStart = 0L
    }

    override fun secureConnectStart(call: Call) {
        tlsStart = System.currentTimeMillis()
        TestService.log("tls_start", mapOf("conn_id" to getConnId()))
    }

    override fun secureConnectEnd(call: Call, handshake: Handshake?) {
        val ms = if (tlsStart > 0) System.currentTimeMillis() - tlsStart else -1L
        TestService.log("tls_end", mapOf(
            "conn_id" to getConnId(), "ms" to ms,
            "tls" to (handshake?.tlsVersion?.toString() ?: "null")
        ))
        tlsStart = 0L
    }

    override fun requestHeadersStart(call: Call) {
        reqStart = System.currentTimeMillis()
        TestService.log("ws_handshake_start", mapOf("conn_id" to getConnId()))
    }

    override fun responseHeadersEnd(call: Call, response: Response) {
        val ms = if (reqStart > 0) System.currentTimeMillis() - reqStart else -1L
        TestService.log("ws_handshake_end", mapOf(
            "conn_id" to getConnId(), "ms" to ms, "code" to response.code
        ))
        reqStart = 0L
    }

    companion object {
        fun factory(getConnId: () -> String): Factory = Factory { DiagEventListener(getConnId) }
    }
}
