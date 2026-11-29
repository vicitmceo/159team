package team159.cc.bg.accounts

import android.accounts.AbstractAccountAuthenticator
import android.accounts.Account
import android.accounts.AccountAuthenticatorResponse
import android.accounts.AccountManager
import android.content.Context
import android.os.Bundle

/** Заглушка аутентификатора — аккаунт нужен только для SyncAdapter. */
class StubAuthenticator(context: Context) : AbstractAccountAuthenticator(context) {

    private fun unsupported(response: AccountAuthenticatorResponse): Bundle {
        response.onError(
            AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION,
            "account is sync-only, operation not supported",
        )
        return Bundle()
    }

    override fun addAccount(
        response: AccountAuthenticatorResponse,
        accountType: String,
        authTokenType: String?,
        requiredFeatures: Array<out String>?,
        options: Bundle?,
    ): Bundle = unsupported(response)

    override fun getAuthToken(
        response: AccountAuthenticatorResponse,
        account: Account,
        authTokenType: String,
        options: Bundle?,
    ): Bundle = unsupported(response)

    override fun getAuthTokenLabel(authTokenType: String): String = authTokenType

    override fun confirmCredentials(
        response: AccountAuthenticatorResponse,
        account: Account,
        options: Bundle?,
    ): Bundle = unsupported(response)

    override fun editProperties(
        response: AccountAuthenticatorResponse,
        accountType: String,
    ): Bundle = unsupported(response)

    override fun updateCredentials(
        response: AccountAuthenticatorResponse,
        account: Account,
        authTokenType: String?,
        options: Bundle?,
    ): Bundle = unsupported(response)

    override fun hasFeatures(
        response: AccountAuthenticatorResponse,
        account: Account,
        features: Array<out String>,
    ): Bundle = Bundle().apply { putBoolean("booleanResult", false) }
}
