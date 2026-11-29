package team159.cc.net

object RealityBridge {
    @Volatile
    var nativeAvailable = false

    fun pingAny(): Boolean = false
}
