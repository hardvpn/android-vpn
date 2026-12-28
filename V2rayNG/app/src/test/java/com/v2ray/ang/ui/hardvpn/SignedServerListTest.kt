package com.v2ray.ang.ui.hardvpn

import com.google.gson.Gson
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
    private val reader = reader("key_id", "content_key", "public_key", "spare_public_key")

    private fun reader(vararg keys: String) =
        checkNotNull(SignedListReader.fromBuild(keys.joinToString(" ") { example[it].asString }))

    private fun version(name: String) = reader.read(ListSection.Home, file(name)).version

    private fun file(name: String) = example["files"].asJsonObject[name].asString

    private fun changed(name: String, at: Int): String {
        val bytes = Base64.getDecoder().decode(file(name))
        bytes[if (at < 0) bytes.size + at else at] = (bytes[if (at < 0) bytes.size + at else at].toInt() xor 1).toByte()
        return Base64.getEncoder().encodeToString(bytes)
    }

    @Test
    fun readsTheListOfEverySection() {
        val home = reader.read(ListSection.Home, file("home") + "\n")
        assertEquals(SignedServerList.Version(1, example["expected_seq"].asLong), home.version)
        assertTrue(home.items.isNotEmpty())
        assertTrue(home.items.any { it.type == SignedServerList.TYPE_LINK && "://" in it.data })
        assertTrue(home.links.values.flatten().all { it.startsWith("https://") })
        assertTrue(reader.read(ListSection.Explore, file("explore")).items.isNotEmpty())
        assertTrue(reader.read(ListSection.OpenVpn, file("openvpn")).items.any { it.type == SignedServerList.TYPE_OPENVPN })
    }

    @Test
    fun refusesWhatThePublisherDidNotSign() {
        assertThrows(IOException::class.java) { reader.read(ListSection.Home, file("home_foreign_signature")) }
        // Key id, section, sequence, nonce, signature and content.
        listOf(4, 5, 13, 20, 40, -1).forEach { at ->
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
        val older = version("home_older")
        val current = version("home")
        assertEquals(SignedLists.Age.Older, SignedLists.age(older, known = current, newestKeyId = 1))
        assertEquals(SignedLists.Age.Same, SignedLists.age(current, known = current, newestKeyId = 1))
        assertEquals(SignedLists.Age.Newer, SignedLists.age(current, known = older, newestKeyId = 1))
    }

    @Test
    fun theSpareKeyEndsTheFirstOneInEverySection() {
        val first = version("home")
        val spare = version("home_spare_key")
        assertEquals(2, spare.keyId)
        assertTrue(spare.sequence < first.sequence)
        assertEquals(SignedLists.Age.Newer, SignedLists.age(spare, known = first, newestKeyId = 1))
        assertEquals(SignedLists.Age.Older, SignedLists.age(first, known = spare, newestKeyId = 2))
        // A section that never had a list with the spare key.
        val nothing = SignedServerList.Version(0, 0)
        assertEquals(SignedLists.Age.Older, SignedLists.age(first, known = nothing, newestKeyId = 2))
        assertEquals(SignedLists.Age.Newer, SignedLists.age(first, known = nothing, newestKeyId = 0))
    }

    @Test
    fun aBuildWithoutSpareKeyAcceptsTheFirstOneOnly() {
        val single = reader("key_id", "content_key", "public_key")
        assertEquals(version("home"), single.read(ListSection.Home, file("home")).version)
        assertThrows(IOException::class.java) { single.read(ListSection.Home, file("home_spare_key")) }
    }

    @Test
    fun theCountryOfThePublisherWinsOverTheName() {
        val data = "client\ndev tun\nremote 203.0.113.5 443 tcp\n<ca>\nCERTDATA\n</ca>\n"
        fun country(code: Any?): String? {
            val json = mapOf("id" to "k1", "type" to "ovpn", "name" to "Germany 37", "cc" to code, "data" to data).filterValues { it != null }
            val item = checkNotNull(reader.item(Gson().toJsonTree(json)))
            val list = SignedServerList(SignedServerList.Version(1, 1), listOf(item), emptyMap())
            return OpenVpnFeedParser.parse(list).servers.single().countryCode
        }
        assertEquals("FR", country("FR"))
        listOf(null, "", "fr", "FRA").forEach { assertEquals("DE", country(it), "$it") }
    }

    @Test
    fun serversOfOneNameStayApart() {
        val home = reader.read(ListSection.Home, file("home")).items
        assertEquals(home.size, home.map { it.id }.distinct().size)
        // The same name and even the same address.
        val data = "client\ndev tun\nremote 203.0.113.5 443 tcp\n<ca>\nCERTDATA\n</ca>\n"
        val items = listOf("k1", "k2").map { SignedServerList.Item(it, SignedServerList.TYPE_OPENVPN, "Germany", data) }
        val servers = OpenVpnFeedParser.parse(SignedServerList(SignedServerList.Version(1, 1), items, emptyMap())).servers
        assertEquals(listOf("k1", "k2"), servers.map { it.id })
    }

    @Test
    fun anEmptyOpenVpnListIsIntendedAndUnknownKindsAreSkipped() {
        assertEquals(0, OpenVpnFeedParser.parse(SignedServerList(SignedServerList.Version(1, 1), emptyList(), emptyMap())).rejected)
        val feed = OpenVpnFeedParser.parse(
            SignedServerList(SignedServerList.Version(1, 1), listOf(SignedServerList.Item("a", "later", "x", "y"), SignedServerList.Item("b", "ovpn", "x", "broken")), emptyMap()),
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
