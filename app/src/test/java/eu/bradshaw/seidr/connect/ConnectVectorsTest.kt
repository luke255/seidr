package eu.bradshaw.seidr.connect

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECPrivateKeySpec

/**
 * The vectors all three apps are held to (`vectors/connect` in Seiðr for Linux, recorded from this code and worked
 * out again in Python): what this version puts on the wire mustn't change without them.
 */
class ConnectVectorsTest {
    private fun cases(file: String) = Json.parseToJsonElement(javaClass.getResource("/connect/$file.json")!!.readText()).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    private fun JsonElement?.hex(): ByteArray = this!!.jsonPrimitive.content.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun JsonObject.text(k: String) = get(k)?.jsonPrimitive?.contentOrNull
    private fun JsonObject.of(k: String) = getValue(k).jsonObject
    private fun own(o: JsonObject) = OwnKeys(o.text("tag")!!, o["key"].hex())
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private fun private(scalar: String): PrivateKey = KeyFactory.getInstance("EC").generatePrivate(
        ECPrivateKeySpec(BigInteger(scalar, 16), (ConnectKeys.newKeyPair().public as ECPublicKey).params))

    @Test
    fun keysComeOutAsRecorded() {
        val seen = cases("keys").onEach { c ->
            val given = c["in"] as? JsonObject ?: return@onEach
            when (c.text("fn")) {
                "account" -> ConnectKeys.account(given.text("username")!!, given.text("password")!!).let {
                    assertEquals(c.of("out").text("key"), it.hex())
                    assertEquals(c.of("out").text("oldTag"), ConnectKeys.oldTag(it))
                }
                "own" -> ConnectKeys.own(given["account"].hex(), given.text("secret")?.let { given["secret"].hex() }).let {
                    assertEquals(c.of("out").text("tag"), it.tag)
                    assertEquals(c.of("out").text("key"), it.key.hex())
                }
                "ownSession" -> assertEquals(c.text("out"), ConnectKeys.ownSession(own(given.of("own")), given["shared"].hex(), given["cKey"].hex(), given["hKey"].hex()).hex())
            }
        }.map { it.text("fn") }
        assertEquals(setOf("account", "own", "ownSession"), seen.toSet() intersect setOf("account", "own", "ownSession"))
    }

    @Test
    fun aLineBetweenOnesOwnDevicesComesOutAsRecorded() {
        val lines = cases("handshakes").filter { it.text("name")!!.startsWith("SLC3") }
        assertEquals(2, lines.size)
        for (c in lines) {
            fun sent(side: String): ByteArray = (c.getValue(side) as JsonArray).fold(ByteArray(0)) { a, b -> a + b.hex() }
                .also { assertEquals("SLC3", it.copyOf(4).decodeToString()); assertEquals(it.size - 6, it[4] * 256 + it[5]) }.let { it.copyOfRange(6, it.size) }
            val cKey = sent("controllerSends"); val hKey = sent("hostSends")
            val given = c.of("given")
            for ((mine, theirs) in listOf("controllerKey" to hKey, "hostKey" to cKey)) {
                val shared = ConnectKeys.agreeOrFail(private(given.of(mine).text("scalar")!!), theirs)
                assertEquals(c.text("key"), ConnectKeys.ownSession(own(given.of("own")), shared, cKey, hKey).hex())
            }
        }
    }
}
