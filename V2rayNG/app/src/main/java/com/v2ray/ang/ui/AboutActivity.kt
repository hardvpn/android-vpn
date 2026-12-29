package com.v2ray.ang.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.extension.toast
import com.v2ray.ang.ui.base.BaseComponentActivity
import com.v2ray.ang.ui.hardvpn.AboutNavigation
import com.v2ray.ang.ui.hardvpn.AboutViewModel
import com.v2ray.ang.ui.hardvpn.HardVpnTheme
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils

/** About and licences, opened from the HardVPN home screen. */
class AboutActivity : BaseComponentActivity() {

    private val viewModel: AboutViewModel by viewModels()

    override fun onResume() {
        super.onResume()
        // The page is always dark, whatever the system theme says.
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    /** Only Android itself can keep apps off the network while no tunnel is up. */
    private fun openVpnSettings() {
        try {
            startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
        } catch (e: ActivityNotFoundException) {
            LogUtil.w(AppConfig.TAG, "About: this device has no VPN settings", e)
            toast(R.string.hv_about_no_vpn_settings)
        }
    }

    @Composable
    override fun ScreenContent() = HardVpnTheme {
        val state by viewModel.uiState.collectAsStateWithLifecycle()
        AboutNavigation(
            state = state,
            onOpenLicense = viewModel::openLicense,
            onOpenVpnSettings = ::openVpnSettings,
            onOpenWebsite = { Utils.openUri(this, AppConfig.WEBSITE_URL) },
            onOpenPrivacy = { Utils.openUri(this, AppConfig.PRIVACY_URL) },
            onOpenSource = { Utils.openUri(this, AppConfig.APP_URL) },
            onOpenUpstream = { Utils.openUri(this, AppConfig.UPSTREAM_URL) },
            onOpenTranslators = { startActivity(Intent(this, TranslatorsActivity::class.java)) },
            onOpenUrl = { Utils.openUri(this, it) },
            onClose = { finish() },
        )
    }
}
