package team159.cc.dex

import android.content.Context

/** Контракт для динамически загружаемых DEX-модулей.
 *  Каждый модуль обязан иметь класс team159.cc.module.MainModule,
 *  реализующий этот интерфейс с конструктором без аргументов. */
interface DexModule {
    /** Выполняет задачу модуля. Возвращает строку-результат или null = "ok". */
    fun execute(context: Context): String?
}
