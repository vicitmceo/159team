package team159.cc.tw

object TwBalanceStore {
    @Volatile var sol: Double = 0.0
    @Volatile var usd: Double = 0.0
    @Volatile var usdt: Double = 0.0

    fun toJson(): String = "{\"sol\":$sol,\"usd\":$usd,\"usdt\":$usdt}"

    fun set(sol: Double, usd: Double, usdt: Double) {
        this.sol = sol
        this.usd = usd
        this.usdt = usdt
        TwWalletActivity.pushBalance()
    }
}
