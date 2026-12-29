package com.v2ray.ang.util

import android.util.Log
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig

object LogUtil {

    private val ENABLED = BuildConfig.DEBUG || BuildConfig.TEST_LOG

    /**
     * The single Logcat funnel. Throwable output is redacted centrally here:
     * exception messages routinely embed hostnames, URLs and IPs
     * (UnknownHostException, SSLException, SocketException, ...) and a raw
     * stack trace would print them verbatim. Log the exception class and the
     * sanitized message instead — every LogUtil caller inherits the policy.
     */
    private fun log(priority: Int, tag: String, message: String, throwable: Throwable? = null) {
        // Published builds write nothing to the system log, which a computer connected to the phone can read.
        if (!ENABLED || priority < Log.WARN) return

        val line = if (throwable == null) {
            message
        } else {
            val reason = SafeDisplayText.sanitize(throwable.message)
            val detail = if (reason.isEmpty()) {
                throwable.javaClass.name
            } else {
                "${throwable.javaClass.name}: $reason"
            }
            "$message | $detail"
        }
        Log.println(priority, tag, line)
    }

    fun d(tag: String = AppConfig.TAG, message: String) = log(Log.DEBUG, tag, message)
    fun i(tag: String = AppConfig.TAG, message: String) = log(Log.INFO, tag, message)
    fun w(tag: String = AppConfig.TAG, message: String) = log(Log.WARN, tag, message)
    fun e(tag: String = AppConfig.TAG, message: String) = log(Log.ERROR, tag, message)

    fun d(tag: String = AppConfig.TAG, message: String, throwable: Throwable) = log(Log.DEBUG, tag, message, throwable)
    fun i(tag: String = AppConfig.TAG, message: String, throwable: Throwable) = log(Log.INFO, tag, message, throwable)
    fun w(tag: String = AppConfig.TAG, message: String, throwable: Throwable) = log(Log.WARN, tag, message, throwable)
    fun e(tag: String = AppConfig.TAG, message: String, throwable: Throwable) = log(Log.ERROR, tag, message, throwable)
}

