package com.v2ray.ang.ui.hardvpn.data

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64

/** Sections of the publisher's encrypted lists. The numbers are part of the file format. */
enum class ListSection(val number: Int, val key: String) {
    Home(1, "home"),
    Explore(2, "explore"),
    OpenVpn(3, "openvpn"),
}

/** One verified list. [items] hold server configurations and must never reach UI state or a log. */
class SignedServerList(
    val version: Version,
    val items: List<Item>,
    /** Where the lists can be found from now on. */
    val links: Map<ListSection, List<String>>,
) {
    /**
     * @property id the server's identity in its section; many servers share one name
     * @property country ISO 3166 code of the address people come out with, when the publisher knows it
     */
    data class Item(val id: String, val type: String, val name: String, val data: String, val country: String? = null)

    /**
     * The order of two lists. A list with the spare key is newer than every list with the first
     * one, because the spare key is only used once the first one is no longer to be trusted.
     */
    data class Version(val keyId: Int, val sequence: Long) : Comparable<Version> {
        override fun compareTo(other: Version): Int = compareValuesBy(this, other, Version::keyId, Version::sequence)
    }

    companion object {
        const val TYPE_LINK = "uri"
        const val TYPE_OPENVPN = "ovpn"
    }
}

/**
 * Opens the publisher's lists (file format 1, "HVS1"). They lie on hosts of others and pass through
 * filtered networks: the encryption hides the servers from both, and the signature keeps anybody
 * else from handing servers to the app. The content key is inside every installed app, so it does
 * not hide the servers from someone who takes the app apart.
 *
 * @param publicKeys the signing keys by the key id in the file
 */
class SignedListReader(contentKey: ByteArray, private val publicKeys: Map<Int, PublicKey>) {

    private val contentKey = SecretKeySpec(contentKey, "AES")

    /** @throws IOException for anything but a list of [section] by the publisher */
    fun read(section: ListSection, text: String): SignedServerList = try {
        open(section, Base64.decode(text.trim()))
    } catch (e: IllegalArgumentException) {
        throw IOException("Not a server list", e)
    } catch (e: GeneralSecurityException) {
        throw IOException("Server list is damaged", e)
    } catch (e: RuntimeException) {
        // Gson reports unexpected types with several of them.
        throw IOException("Server list is not understood", e)
    }

    private fun open(section: ListSection, file: ByteArray): SignedServerList {
        if (file.size <= HEADER_SIZE || !file.copyOf(MAGIC.size).contentEquals(MAGIC)) throw IOException("Not a server list")
        val signatureEnd = HEADER_SIZE + 1 + (file[HEADER_SIZE].toInt() and 0xff)
        if (file.size <= signatureEnd) throw IOException("Server list is cut off")
        val keyId = file[KEY_ID_AT].toInt()
        val publicKey = publicKeys[keyId] ?: throw IOException("Server list has an unknown key")
        val valid = Signature.getInstance("SHA256withECDSA").run {
            initVerify(publicKey)
            update(file, 0, HEADER_SIZE)
            update(file, signatureEnd, file.size - signatureEnd)
            verify(file, HEADER_SIZE + 1, signatureEnd - HEADER_SIZE - 1)
        }
        if (!valid) throw IOException("Server list has a wrong signature")
        if (file[SECTION_AT].toInt() != section.number) throw IOException("Another server list")

        val plain = ByteBuffer.wrap(Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, contentKey, GCMParameterSpec(TAG_BITS, file, NONCE_AT, HEADER_SIZE - NONCE_AT))
            updateAAD(file, 0, HEADER_SIZE)
            doFinal(file, signatureEnd, file.size - signatureEnd)
        })
        val packed = plain.int
        if (packed !in 0..plain.remaining()) throw IOException("Server list is cut off")
        val json = JsonParser.parseString(unpack(plain.array(), plain.position(), packed)).asJsonObject
        val sequence = ByteBuffer.wrap(file, SEQUENCE_AT, Long.SIZE_BYTES).long
        if (json["section"].asString != section.key || json["seq"].asLong != sequence) throw IOException("Another server list")
        return SignedServerList(SignedServerList.Version(keyId, sequence), json["items"].asJsonArray.mapNotNull(::item), links(json["links"]))
    }

    private fun unpack(bytes: ByteArray, offset: Int, length: Int): String {
        val out = ByteArrayOutputStream()
        GZIPInputStream(ByteArrayInputStream(bytes, offset, length)).use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                out.write(buffer, 0, count)
                if (out.size() > MAX_UNPACKED_BYTES) throw IOException("Server list is too large")
            }
        }
        return out.toString("UTF-8")
    }

    internal fun item(element: JsonElement): SignedServerList.Item? {
        val item = element as? JsonObject ?: return null
        return SignedServerList.Item(
            id = item["id"]?.asString?.takeIf(ITEM_ID::matches) ?: return null,
            type = item["type"]?.asString ?: return null,
            name = item["name"]?.asString.orEmpty(),
            data = item["data"]?.asString ?: return null,
            country = item["cc"]?.asString?.takeIf { code -> code.length == 2 && code.all { it in 'A'..'Z' } },
        )
    }

    private fun links(element: JsonElement?): Map<ListSection, List<String>> {
        val links = element as? JsonObject ?: return emptyMap()
        return ListSection.entries.associateWith { section ->
            (links[section.key]?.asJsonArray?.toList() ?: emptyList()).map { it.asString }.filter { it.startsWith("https://") }
        }.filterValues { it.isNotEmpty() }
    }

    companion object {
        private val MAGIC = "HVS1".toByteArray()
        private val ITEM_ID = Regex("[A-Za-z0-9_-]{1,64}")
        private const val KEY_ID_AT = 4
        private const val SECTION_AT = 5
        private const val SEQUENCE_AT = 6
        private const val NONCE_AT = 14
        private const val HEADER_SIZE = 26
        private const val TAG_BITS = 128
        private const val SPARE_KEY_ID = 2
        private const val MAX_UNPACKED_BYTES = 8 * 1024 * 1024

        /**
         * @param keys what the build writes, separated by spaces: key id, content key, public key and,
         *   when the publisher has one, the spare public key
         */
        fun fromBuild(keys: String): SignedListReader? {
            val parts = keys.split(' ').takeIf { it.size in 3..4 } ?: return null
            val publicKeys = mutableMapOf(parts[0].toInt() to publicKey(parts[2]))
            parts.getOrNull(3)?.let { publicKeys[SPARE_KEY_ID] = publicKey(it) }
            return SignedListReader(Base64.decode(parts[1]), publicKeys)
        }

        private fun publicKey(encoded: String): PublicKey =
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.decode(encoded)))
    }
}
