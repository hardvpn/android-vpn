package com.v2ray.ang.ui.base

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import com.v2ray.ang.AngApplication
import com.v2ray.ang.extension.toast
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.extension.toastSuccess
import com.v2ray.ang.handler.AppLocaleManager

/**
 * Base ViewModel that encapsulates common UI event handling logic.
 */
abstract class BaseViewModel(application: Application) : AndroidViewModel(application) {

    /**
     * Safe access to custom application instance.
     */
    protected val app: AngApplication by lazy {
        application as AngApplication
    }

    protected val localizedContext: Context
        get() = AppLocaleManager.localizedContext(app)

    /**
     * Send neutral toast event (Resource ID).
     */
    fun toast(resId: Int) {
        localizedContext.toast(resId)
    }

    /**
     * Send neutral toast event (String).
     */
    fun toast(message: String) {
        app.toast(message)
    }

    /**
     * Send success toast event (Resource ID).
     */
    fun toastSuccess(resId: Int) {
        localizedContext.toastSuccess(resId)
    }

    /**
     * Send success toast event (String).
     */
    fun toastSuccess(message: String) {
        app.toastSuccess(message)
    }

    /**
     * Send error toast event (Resource ID).
     */
    fun toastError(resId: Int) {
        localizedContext.toastError(resId)
    }

    /**
     * Send error toast event (String).
     */
    fun toastError(message: String) {
        app.toastError(message)
    }

    /**
     * Get string from resource ID.
     */
    fun getString(resId: Int): String {
        return localizedContext.getString(resId)
    }

    /**
     * Get formatted string from resource ID.
     */
    fun getString(resId: Int, vararg formatArgs: Any?): String {
        return localizedContext.getString(resId, *formatArgs)
    }

    /**
     * Get a localized quantity string from a plurals resource.
     */
    fun getQuantityString(resId: Int, quantity: Int, vararg formatArgs: Any): String {
        return localizedContext.resources.getQuantityString(resId, quantity, *formatArgs)
    }
}
