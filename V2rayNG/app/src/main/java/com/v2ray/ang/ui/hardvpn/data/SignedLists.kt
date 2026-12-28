package com.v2ray.ang.ui.hardvpn.data

import android.content.res.AssetManager
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import java.io.FileNotFoundException
import java.io.IOException

/** Updates the publisher's encrypted lists and remembers which version and links were the last ones. */
object SignedLists {

    private const val KEY_SEQUENCE = "hardvpn_signed_sequence_"
    private const val KEY_KEY_ID = "hardvpn_signed_key_"
    private const val KEY_LINKS = "hardvpn_signed_links_"
    private const val KEY_COPIES = "hardvpn_signed_copies_"
    private const val KEY_STARTER = "hardvpn_signed_starter_"

    private val reader by lazy { SignedListReader.fromBuild(BuildConfig.LIST_KEYS) }

    /** What to do with a verified list. */
    enum class Age { Older, Same, Newer }

    /** The copy of a list that lay at an address the last time. */
    private data class Copy(val url: String, val etag: String, val keyId: Int, val sequence: Long) {
        val version get() = SignedServerList.Version(keyId, sequence)
    }

    /**
     * @param builtIn links shipped with the app; always tried as well, so that a wrong link in a list
     *   cannot cut the app off
     * @param hasServers false when the saved list is gone, so that the same version is taken again
     * @param store saves the servers and returns false when none of them is usable
     */
    fun update(
        section: ListSection,
        listId: String,
        builtIn: List<String>,
        hasServers: Boolean,
        store: (SignedServerList) -> Boolean,
    ): Boolean {
        val reader = reader ?: return false
        // The publisher puts the best place first.
        val learned = MmkvManager.decodeSettingsString(KEY_LINKS + section.key).orEmpty().split(' ').filter { it.isNotEmpty() }
        val urls = (learned + builtIn).distinct()
        val copies = JsonUtil.fromJsonSafe(MmkvManager.decodeSettingsString(KEY_COPIES + section.key).orEmpty(), Array<Copy>::class.java)
            .orEmpty().filter { it.url in urls }.associateBy { it.url }.toMutableMap()
        val known = known(section)
        // Without servers the whole list is needed again.
        fun useful(url: String) = copies[url]?.takeIf { hasServers && it.version <= known }
        return ListDownload.fromFirst(listId, urls, etagOf = { useful(it)?.etag }) { answer ->
            if (answer.text == null) {
                if (useful(answer.url)?.version != known) throw IOException("Server list is an old copy")
                return@fromFirst ListDownload.Verdict.UpToDate
            }
            val list = reader.read(section, answer.text)
            val verdict = take(section, list, hasServers, store)
            if (verdict != ListDownload.Verdict.Unusable) {
                if (answer.etag == null) copies -= answer.url
                else copies[answer.url] = Copy(answer.url, answer.etag, list.version.keyId, list.version.sequence)
                MmkvManager.encodeSettings(KEY_COPIES + section.key, JsonUtil.toJson(copies.values))
            }
            verdict
        }
    }

    /**
     * Takes the list that was put into the APK, for a first start where every link is blocked. Asked
     * once per app version; a list that was downloaded since then is newer and stays.
     *
     * @return true when the stored servers changed
     */
    fun installStarter(assets: AssetManager, section: ListSection, store: (SignedServerList) -> Boolean): Boolean {
        val reader = reader ?: return false
        if (MmkvManager.decodeSettingsInt(KEY_STARTER + section.key, 0) == BuildConfig.VERSION_CODE) return false
        val installed = try {
            val list = reader.read(section, assets.open("${section.key}.txt").bufferedReader().use { it.readText() })
            take(section, list, hasServers = true, store) == ListDownload.Verdict.Stored
        } catch (_: FileNotFoundException) {
            false // A build without starter lists.
        } catch (e: IOException) {
            LogUtil.w(AppConfig.TAG, "Starter list was not taken, section=${section.key}, ${e.message}")
            false
        }
        MmkvManager.encodeSettings(KEY_STARTER + section.key, BuildConfig.VERSION_CODE)
        return installed
    }

    private fun take(
        section: ListSection,
        list: SignedServerList,
        hasServers: Boolean,
        store: (SignedServerList) -> Boolean,
    ): ListDownload.Verdict {
        when (age(list.version, known(section), newestKeyId())) {
            Age.Older -> throw IOException("Server list is an old copy")
            Age.Same -> if (hasServers) return ListDownload.Verdict.UpToDate
            Age.Newer -> Unit
        }
        if (!store(list)) return ListDownload.Verdict.Unusable
        // Links from lists of a key that was given up are no longer to be trusted either.
        if (list.version.keyId > newestKeyId()) ListSection.entries.forEach { MmkvManager.encodeSettings(KEY_LINKS + it.key, "") }
        MmkvManager.encodeSettings(KEY_KEY_ID + section.key, list.version.keyId)
        MmkvManager.encodeSettings(KEY_SEQUENCE + section.key, list.version.sequence)
        list.links.forEach { (changed, links) ->
            MmkvManager.encodeSettings(KEY_LINKS + changed.key, links.joinToString(" "))
        }
        return ListDownload.Verdict.Stored
    }

    /** Also true for a list that the publisher emptied. */
    fun wasLoaded(section: ListSection): Boolean = known(section).sequence > 0L

    private fun known(section: ListSection) = SignedServerList.Version(
        MmkvManager.decodeSettingsInt(KEY_KEY_ID + section.key, 0),
        MmkvManager.decodeSettingsLong(KEY_SEQUENCE + section.key, 0L),
    )

    /** The newest key that signed an accepted list of any section. */
    private fun newestKeyId(): Int = ListSection.entries.maxOf { known(it).keyId }

    /** @param newestKeyId lists with an earlier key are refused in every section */
    internal fun age(version: SignedServerList.Version, known: SignedServerList.Version, newestKeyId: Int): Age = when {
        version.keyId < newestKeyId || version < known -> Age.Older
        version == known -> Age.Same
        else -> Age.Newer
    }
}
