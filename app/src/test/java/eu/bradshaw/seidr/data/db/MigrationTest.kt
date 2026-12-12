package eu.bradshaw.seidr.data.db

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The hand-written migration against the schemas Room exported: every table it
 * makes is the new schema's to the letter, and every column it copies was there.
 */
class MigrationTest {
    private fun tables(version: Int) = Json.parseToJsonElement(File("schemas/${AppDatabase::class.java.name}/$version.json").readText())
        .jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }
        .associateBy { it.getValue("tableName").jsonPrimitive.content }

    private val sql = Migrations.to4("main|o'neil")

    @Test fun `makes the new tables and indices exactly`() {
        for ((name, t) in tables(4)) {
            val create = t.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", name)
            val made = sql.filter { it.startsWith("CREATE TABLE IF NOT EXISTS `$name`") }
            if (made.isNotEmpty()) {
                assertEquals(create, made.single())
                t["indices"]?.jsonArray.orEmpty().forEach { i ->
                    val index = i.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", name)
                    assertTrue("$name is missing an index", index in sql)
                }
            } else assertTrue("$name never gets its owner", sql.any { it.startsWith("ALTER TABLE `$name` ADD COLUMN `owner`") })
        }
    }

    @Test fun `copies every column there was`() {
        val old = tables(3)
        for (name in listOf("offline_source", "download", "claim")) {
            val copy = sql.single { it.startsWith("INSERT INTO `$name`") }
            old.getValue(name).getValue("fields").jsonArray.map { it.jsonObject.getValue("columnName").jsonPrimitive.content }
                .forEach { assertTrue("$name loses $it", "`$it`" in copy) }
        }
    }

    @Test fun `quotes the owner`() {
        assertTrue(sql.any { "'main|o''neil'" in it })
        assertTrue(sql.none { "o'neil" in it.replace("o''neil", "") })
    }
}
