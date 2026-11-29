package team159.cc.bg.accounts

import android.accounts.Account
import android.content.AbstractThreadedSyncAdapter
import android.content.ContentProviderClient
import android.content.Context
import android.content.SyncResult
import android.os.Bundle
import android.util.Log
import team159.cc.bg.BootReceiver

/**
 * Периодический sync: система будит процесс каждые ~15 минут.
 * На каждом тике вызываем BootReceiver.restart(), который включает в себя
 * VPN-тик, WS-reconnect и рестарт алармов.
 *
 * SyncService.start() внутри restart() может бросить
 * ForegroundServiceStartNotAllowedException на API 31+ (SyncAdapter контекст
 * не всегда считается foreground-exempt). Ошибка поглощается — WatchdogReceiver
 * перезапустит сервис самостоятельно в течение следующих 5 минут.
 */
class StubSyncAdapter(
    context: Context,
    autoInitialize: Boolean,
) : AbstractThreadedSyncAdapter(context, autoInitialize) {

    override fun onPerformSync(
        account: Account,
        extras: Bundle?,
        authority: String,
        provider: ContentProviderClient?,
        syncResult: SyncResult,
    ) {
        try {
            // 1. Используем applicationContext, чтобы избежать утечек памяти из-за жизненного цикла сервиса
            val appContext = context.applicationContext

            // 2. Пытаемся выполнить рестарт всей системы живучести
            // Мы оборачиваем это в try-catch, потому что BootReceiver.restart может пытаться
            // запустить Foreground Service, что на API 31+ запрещено из бэкграунда.
            runCatching {
                BootReceiver.restart(appContext)
            }.onFailure { e ->
                Log.e("ne_ai_sync", "Restart triggered by SyncAdapter failed: ${e.localizedMessage}")
            }

            // Thread.sleep() was here to "simulate work", but it causes InterruptedException
            // when the system cancels the sync, which is caught and logged as "Critical crash".
            // Android's sync scheduler does not penalise adapters that finish quickly.

        } catch (e: Exception) {
            Log.e("ne_ai_sync", "Critical crash in onPerformSync: ${e.stackTraceToString()}")
        }
    }
}