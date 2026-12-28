package com.v2ray.ang.ui.hardvpn.data

import com.v2ray.ang.BuildConfig
import com.v2ray.ang.handler.MmkvManager
import java.io.IOException

/** Updates the publisher's encrypted lists and remembers which version and links were the last ones. */
object SignedLists {

    private const val KEY_SEQUENCE = "hardvpn_signed_sequence_"
    private const val KEY_KEY_ID = "hardvpn_signed_key_"
    private const val KEY_LINKS = "hardvpn_signed_links_"

    private val reader by lazy { SignedListReader.fromBuild(BuildConfig.LIST_KEYS) }

    /** What to do with a verified list. */
    enum class Age { Older, Same, Newer }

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
        val known = known(section)
        // In random order, which spreads the downloads over the places.
        val learned = MmkvManager.decodeSettingsString(KEY_LINKS + section.key).orEmpty().split(' ').filter { it.isNotEmpty() }
        return ListDownload.fromFirst(listId, learned.shuffled() + (builtIn - learned.toSet()).shuffled()) { body ->
            val list = reader.read(section, body)
            when (age(list.version, known, newestKeyId())) {
                Age.Older -> throw IOException("Server list is an old copy")
                Age.Same -> if (hasServers) return@fromFirst ListDownload.Verdict.UpToDate
                Age.Newer -> Unit
            }
            if (!store(list)) return@fromFirst ListDownload.Verdict.Unusable
            // Links from lists of a key that was given up are no longer to be trusted either.
            if (list.version.keyId > newestKeyId()) ListSection.entries.forEach { MmkvManager.encodeSettings(KEY_LINKS + it.key, "") }
            MmkvManager.encodeSettings(KEY_KEY_ID + section.key, list.version.keyId)
            MmkvManager.encodeSettings(KEY_SEQUENCE + section.key, list.version.sequence)
            list.links.forEach { (changed, links) ->
                MmkvManager.encodeSettings(KEY_LINKS + changed.key, links.joinToString(" "))
            }
            ListDownload.Verdict.Stored
        }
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
