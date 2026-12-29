package com.v2ray.ang.ui.base

import android.os.Bundle
import com.v2ray.ang.enums.PermissionType
import com.v2ray.ang.helper.PermissionHelper

/** For activities that ask for a permission; the others extend [BaseComponentActivity] directly. */
abstract class HelperBaseComponentActivity : BaseComponentActivity() {

    private lateinit var permissionRequester: PermissionHelper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permissionRequester = PermissionHelper(this)
    }

    /** Runs [onGranted] once the permission is there, and asks for it first where it is not. */
    protected fun checkAndRequestPermission(
        permissionType: PermissionType,
        onGranted: () -> Unit
    ) {
        permissionRequester.request(permissionType, onGranted)
    }
}
