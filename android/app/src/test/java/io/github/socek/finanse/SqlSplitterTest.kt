package io.github.socek.finanse

import io.github.socek.finanse.data.SqlSplitter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SqlSplitterTest {
    @Test
    fun keepsTriggerBodiesWhole() {
        val sql = """
            -- komentarz; ze średnikiem
            CREATE TABLE a (x TEXT DEFAULT 'a;b');
            CREATE TRIGGER t AFTER INSERT ON a BEGIN
                INSERT INTO a VALUES (CASE WHEN NEW.x = ';' THEN 'y' END);
                UPDATE a SET x = 'z';
            END;
            /* komentarz blokowy; */
            DROP TABLE a;
        """.trimIndent()
        val statements = SqlSplitter.split(sql)
        assertEquals(3, statements.size)
        assertTrue(statements[1].startsWith("CREATE TRIGGER"))
        assertTrue(statements[1].endsWith("END;"))
        assertTrue(statements[2].endsWith("DROP TABLE a;"))
    }

    @Test
    fun skipsCommentOnlyStatements() {
        assertEquals(listOf("SELECT 1;"), SqlSplitter.split("-- tylko komentarz\n;\nSELECT 1;\n-- koniec"))
    }

    /** Liczby instrukcji sprawdzone na prawdziwej bazie skryptem w Pythonie (sqlite3.complete_statement). */
    @Test
    fun splitsDesktopMigrations() {
        val directory = File(System.getProperty("finanse.migrations") ?: "../../finanse/migrations")
        val expected = mapOf(
            1 to 6, 2 to 11, 3 to 13, 4 to 4, 5 to 25, 6 to 9,
            7 to 17, 8 to 23, 9 to 10, 10 to 4, 11 to 9, 12 to 4,
            13 to 7, 14 to 9, 15 to 21, 16 to 146,
        )
        val files = directory.listFiles { file -> file.name.endsWith(".sql") }.orEmpty().associateBy { it.name.take(3).toInt() }
        for ((number, count) in expected) {
            val statements = SqlSplitter.split(files.getValue(number).readText())
            assertEquals("migracja $number", count, statements.size)
            statements.forEach { assertTrue(it.endsWith(";")) }
        }
    }
}
