package team159.cc.module

import android.content.Context
import android.util.Log

class MainModule {
    fun execute(context: Context): String {
        Log.i("MainModule", "hello, success")
        return "hello, success"
    }
}
