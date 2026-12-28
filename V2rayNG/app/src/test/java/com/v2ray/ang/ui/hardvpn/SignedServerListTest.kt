package com.v2ray.ang.ui.hardvpn

import com.google.gson.JsonParser
import com.v2ray.ang.ui.hardvpn.data.ListSection
import com.v2ray.ang.ui.hardvpn.data.SignedListReader
import com.v2ray.ang.ui.hardvpn.data.SignedLists
import com.v2ray.ang.ui.hardvpn.data.SignedServerList
import com.v2ray.ang.ui.hardvpn.data.openvpn.OpenVpnFeedParser
import com.v2ray.ang.ui.hardvpn.data.parseBuiltInSources
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.Base64

/** The files come from the publisher's server and hold test keys only. */
class SignedServerListTest {

    private val example = JsonParser.parseString(
        checkNotNull(javaClass.getResource("/signed_server_lists.json")).readText(),
    ).asJsonObject
    private val reader = checkNotNull(
        SignedListReader.fromBuild(listOf("key_id", "content_key", "public_key").joinToString(" ") { example[it].asString }),
    )

    private fun file(name: String) = example["files"].asJsonObject[name].asString

    private fun changed(name: String, at: Int): String {
        val bytes = Base64.getDecoder().decode(file(name))
        bytes[if (at < 0) bytes.size + at else at] = (bytes[if (at < 0) bytes.size + at else at].toInt() xor 1).toByte()
        return Base64.getEncoder().encodeToString(bytes)
    }

    @Test
    fun readsTheListOfEverySection() {
        val home = reader.read(ListSection.Home, file("home") + "\n")
        assertEquals(example["expected_seq"].asLong, home.sequence)
        assertTrue(home.items.isNotEmpty())
        assertTrue(home.items.any { it.type == SignedServerList.TYPE_LINK && "://" in it.data })
        assertTrue(home.links.values.flatten().all { it.startsWith("https://") })
        assertTrue(reader.read(ListSection.Explore, file("explore")).items.isNotEmpty())
        assertTrue(reader.read(ListSection.OpenVpn, file("openvpn")).items.any { it.type == SignedServerList.TYPE_OPENVPN })
    }

    @Test
    fun refusesWhatThePublisherDidNotSign() {
        assertThrows(IOException::class.java) { reader.read(ListSection.Home, file("home_foreign_signature")) }
        // Section, sequence, nonce, signature and content.
        listOf(5, 13, 20, 40, -1).forEach { at ->
            assertThrows(IOException::class.java, { reader.read(ListSection.Home, changed("home", at)) }, "$at")
        }
    }

    @Test
    fun refusesTheListOfAnotherSection() {
        assertThrows(IOException::class.java) { reader.read(ListSection.Home, file("explore")) }
    }

    @Test
    fun refusesBlockPagesAndCutFiles() {
        val list = file("home")
        listOf("", "<html>blocked</html>", "HVS1", list.take(40), list.take(200), list.dropLast(400)).forEach {
            assertThrows(IOException::class.java, { reader.read(ListSection.Home, it) }, it.take(20))
        }
    }

    @Test
    fun anOlderCopyNeverReplacesTheSavedList() {
        val older = reader.read(ListSection.Home, file("home_older")).sequence
        val current = reader.read(ListSection.Home, file("home")).sequence
        assertEquals(SignedLists.Age.Older, SignedLists.age(older, known = current))
        assertEquals(SignedLists.Age.Same, SignedLists.age(current, known = current))
        assertEquals(SignedLists.Age.Newer, SignedLists.age(current, known = older))
    }

    @Test
    fun anEmptyOpenVpnListIsIntendedAndUnknownKindsAreSkipped() {
        assertEquals(0, OpenVpnFeedParser.parse(SignedServerList(1, emptyList(), emptyMap())).rejected)
        val feed = OpenVpnFeedParser.parse(
            SignedServerList(1, listOf(SignedServerList.Item("later", "x", "y"), SignedServerList.Item("ovpn", "x", "broken")), emptyMap()),
        )
        assertEquals(0, feed.servers.size)
        assertEquals(1, feed.rejected)
    }

    @Test
    fun aBuildWithoutKeysReadsNoEncryptedList() {
        assertNull(SignedListReader.fromBuild(""))
    }

    @Test
    fun encryptedListsAreRecognisedBesidePlainOnes() {
        val parsed = parseBuiltInSources(
            "home.1\tA\thttps://a.example/s\n\nhome.signed\tB\thttps://b.example/s https://c.example/s\nopenvpn.signed\tC\thttps://c.example/o",
        )
        assertEquals(listOf(null, ListSection.Home), parsed.xray.map { it.signed })
        assertEquals(2, parsed.xray.map { it.id }.distinct().size)
        assertTrue(parsed.openVpn.single().signed)
    }
}
