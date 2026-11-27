package vn.asis.core.common

import android.util.Log

object AsisLog {
    private const val TAG = "ASIS"

    fun d(message: String) {
        Log.d(TAG, message)
    }

    fun i(message: String) {
        Log.i(TAG, message)
    }

    fun w(message: String, tr: Throwable? = null) {
        if (tr != null) Log.w(TAG, message, tr) else Log.w(TAG, message)
    }

    fun e(message: String, tr: Throwable? = null) {
        if (tr != null) Log.e(TAG, message, tr) else Log.e(TAG, message)
    }
}
