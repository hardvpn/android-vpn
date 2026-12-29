package com.v2ray.ang.handler

import android.content.Context
import android.content.res.AssetManager
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.ANG_PACKAGE
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.SecureRandom
import java.util.Locale

object SettingsManager {

    fun initApp(context: Context) {
        protectLocalProxy(context)
        initRoutingRulesets(context)
    }

    /**
     * Gives the local proxy a random password. Without one every app on the phone could use the
     * tunnel, and find out the address of the server through it. The lock is needed because the
     * processes of this app start at the same time, and a running session keeps what it read.
     */
    private fun protectLocalProxy(context: Context) {
        fun isSet() = getSocksUsername() != null && getSocksPassword() != null
        if (isSet()) return
        try {
            RandomAccessFile(File(context.filesDir, "local_proxy.lock"), "rw").use { file ->
                file.channel.lock().use {
                    if (isSet()) return
                    val password = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(Locale.ROOT, it) }
                    MmkvManager.encodeSettings(AppConfig.PREF_SOCKS_USERNAME, "local")
                    MmkvManager.encodeSettings(AppConfig.PREF_SOCKS_PASSWORD, password)
                }
            }
        } catch (e: IOException) {
            LogUtil.e(AppConfig.TAG, "Settings: the local proxy stays without a password", e)
        }
    }

    /** Stores the routing rules the app comes with: Iranian, Chinese and Russian sites go direct. */
    private fun initRoutingRulesets(context: Context) {
        if (!MmkvManager.decodeRoutingRulesets().isNullOrEmpty()) return
        val assets = Utils.readTextFromAssets(context, AppConfig.ROUTING_RULES_FILE)
        val rules = JsonUtil.fromJsonSafe(assets, Array<RulesetItem>::class.java)?.toMutableList() ?: return
        MmkvManager.encodeRoutingRulesets(rules)
    }

    fun getSocksUsername(): String? {
        return MmkvManager.decodeSettingsString(AppConfig.PREF_SOCKS_USERNAME)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun getSocksPassword(): String? {
        return MmkvManager.decodeSettingsString(AppConfig.PREF_SOCKS_PASSWORD)?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * Initialize assets.
     * @param context The application context.
     * @param assets The AssetManager.
     */
    fun initAssets(context: Context, assets: AssetManager) {
        val extFolder = Utils.userAssetPath(context)
        if (extFolder.isEmpty()) {
            LogUtil.e(ANG_PACKAGE, "asset copy failed: user asset path unavailable")
            return
        }

        val geo = arrayOf(AppConfig.GEOSITE_DAT, AppConfig.GEOIP_DAT, AppConfig.GEOIP_ONLY_CN_PRIVATE_DAT)
        val available = try {
            assets.list("")?.toList().orEmpty()
        } catch (e: Exception) {
            LogUtil.e(ANG_PACKAGE, "asset copy failed", e)
            return
        }

        // Copy (or repair) each geodata file independently: Xray cannot parse
        // any config referencing geosite:/geoip: rules until the matching
        // .dat exists, complete, in this folder. Files arrive inside the APK
        // (bundled into the libv2ray AAR assets upstream), so this works fully
        // offline on first launch. A file that is missing from the APK cannot
        // be fabricated here; that is logged instead of failing silently.
        for (name in geo) {
            if (name !in available) {
                if (name != AppConfig.GEOIP_ONLY_CN_PRIVATE_DAT) {
                    LogUtil.e(ANG_PACKAGE, "geodata asset missing from APK assets: $name")
                }
                continue
            }
            val target = File(extFolder, name)
            val expectedSize = try {
                assets.openFd(name).use { it.length }
            } catch (e: Exception) {
                -1L // Compressed asset: size unknown, completeness checked by copy.
            }
            if (GeoAssetFiles.isComplete(target, expectedSize)) continue
            val installed = try {
                GeoAssetFiles.installIfNeeded(target, expectedSize) { assets.open(name) }
            } catch (e: Exception) {
                LogUtil.e(ANG_PACKAGE, "asset copy failed for $name", e)
                false
            }
            if (installed) {
                LogUtil.i(AppConfig.TAG, "Copied from apk assets folder to ${target.absolutePath}")
            } else {
                LogUtil.e(ANG_PACKAGE, "asset copy failed for $name: incomplete or failed copy")
            }
        }
    }
}
