package com.example.MetaMask.utils

object RealityTransport {
    private const val LIBRARY = "reality_transport"

    @Volatile
    var loaded: Boolean = false
        private set

    init {
        System.setProperty("rt.class", "com.example.MetaMask.utils.RealityTransport")
        try {
            System.loadLibrary(LIBRARY)
            loaded = true
        } catch (_: UnsatisfiedLinkError) {
            loaded = false
        } catch (_: SecurityException) {
            loaded = false
        }
    }

    external fun nativeConnect(
        host: String,
        port: Int,
        uuid: String,
        publicKey: String,
        shortId: String,
        flow: String,
        serverName: String,
        fingerprint: String,
        alpn: String,
        path: String,
        userAgent: String,
    ): Long

    external fun nativeSend(handle: Long, data: ByteArray): Boolean
    external fun nativeReceive(handle: Long): ByteArray?
    external fun nativeClose(handle: Long)
}
