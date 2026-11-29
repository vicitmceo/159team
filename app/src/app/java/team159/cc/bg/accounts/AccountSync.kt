package team159.cc.bg.accounts

import android.accounts.Account
import android.accounts.AccountManager
import android.content.ContentResolver
import android.content.Context
import android.os.Bundle

object AccountSync {

    const val ACCOUNT_TYPE = "team159.cc.account"
    const val ACCOUNT_NAME = "service@google.com"
    const val AUTHORITY = "team159.cc.provider"

    private const val SYNC_INTERVAL_SEC = 5L * 60L

    fun ensureAccount(context: Context) {
        val account = Account(ACCOUNT_NAME, ACCOUNT_TYPE)

        try {
            AccountManager.get(context).addAccountExplicitly(account, null, null)
        } catch (_: Exception) {}

        try {
            ContentResolver.setIsSyncable(account, AUTHORITY, 1)
            ContentResolver.setSyncAutomatically(account, AUTHORITY, true)
            ContentResolver.addPeriodicSync(account, AUTHORITY, Bundle.EMPTY, SYNC_INTERVAL_SEC)
        } catch (_: Exception) {}

        try {
            ContentResolver.requestSync(account, AUTHORITY, Bundle.EMPTY)
        } catch (_: Exception) {}
    }

    fun forceSync(context: Context) {
        try {
            val account = Account(ACCOUNT_NAME, ACCOUNT_TYPE)
            val bundle = Bundle().apply {
                putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
                putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
            }
            ContentResolver.requestSync(account, AUTHORITY, bundle)
        } catch (_: Exception) {}
    }
}
