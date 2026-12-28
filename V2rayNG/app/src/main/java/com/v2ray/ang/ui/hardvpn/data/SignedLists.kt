package com.v2ray.ang.ui.hardvpn.data

import com.v2ray.ang.BuildConfig
import com.v2ray.ang.handler.MmkvManager
import java.io.IOException

/** Updates the publisher's encrypted lists and remembers which version and links were the last ones. */
object SignedLists {

    private const val KEY_SEQUENCE = "hardvpn_signed_sequence_"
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
        val known = sequence(section)
        // In random order, which spreads the downloads over the places.
        val learned = MmkvManager.decodeSettingsString(KEY_LINKS + section.key).orEmpty().split(' ').filter { it.isNotEmpty() }
        return ListDownload.fromFirst(listId, learned.shuffled() + (builtIn - learned.toSet()).shuffled()) { body ->
            val list = reader.read(section, body)
            when (age(list.sequence, known)) {
                Age.Older -> throw IOException("Server list is an old copy")
                Age.Same -> if (hasServers) return@fromFirst ListDownload.Verdict.UpToDate
                Age.Newer -> Unit
            }
            if (!store(list)) return@fromFirst ListDownload.Verdict.Unusable
            MmkvManager.encodeSettings(KEY_SEQUENCE + section.key, list.sequence)
            list.links.forEach { (changed, links) ->
                MmkvManager.encodeSettings(KEY_LINKS + changed.key, links.joinToString(" "))
            }
            ListDownload.Verdict.Stored
        }
    }

    /** Also true for a list that the publisher emptied. */
    fun wasLoaded(section: ListSection): Boolean = sequence(section) > 0L

    private fun sequence(section: ListSection) = MmkvManager.decodeSettingsLong(KEY_SEQUENCE + section.key, 0L)

    internal fun age(sequence: Long, known: Long): Age = when {
        sequence < known -> Age.Older
        sequence == known -> Age.Same
        else -> Age.Newer
    }
}
