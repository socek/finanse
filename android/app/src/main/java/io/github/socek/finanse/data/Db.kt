package io.github.socek.finanse.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver

/** Dane nie przeszły walidacji; `errors` to komunikaty dla użytkownika. */
class ValidationException(val errors: List<String>) : Exception(errors.joinToString("\n")) {
    constructor(error: String) : this(listOf(error))
}

/**
 * Jedno połączenie z bazą, używane z wielu wątków po kolei. Zapisy idą przez [operation],
 * które – jak `with db:` w aplikacji na komputer – łączy zmiany w jedną operację dziennika.
 */
class Db private constructor(val path: String, private val connection: SQLiteConnection) {
    private val lock = Any()

    fun <T> query(sql: String, vararg args: Any?, map: (SQLiteStatement) -> T): List<T> =
        synchronized(lock) {
            withStatement(sql, args) { statement ->
                val rows = mutableListOf<T>()
                while (statement.step()) rows.add(map(statement))
                rows
            }
        }

    fun <T> one(sql: String, vararg args: Any?, map: (SQLiteStatement) -> T): T? =
        query(sql, *args, map = map).firstOrNull()

    fun long(sql: String, vararg args: Any?): Long =
        one(sql, *args) { if (it.isNull(0)) 0L else it.getLong(0) } ?: 0L

    fun exec(sql: String, vararg args: Any?) {
        synchronized(lock) {
            withStatement(sql, args) { statement -> while (statement.step()) Unit }
        }
    }

    fun insert(sql: String, vararg args: Any?): Long = synchronized(lock) {
        exec(sql, *args)
        long("SELECT last_insert_rowid()")
    }

    /** Transakcja zapisu zapisana w dzienniku jako jedna operacja. */
    fun <T> operation(block: () -> T): T = synchronized(lock) {
        exec("BEGIN IMMEDIATE")
        try {
            val operationId = insert("INSERT INTO operations DEFAULT VALUES")
            val result = block()
            exec("UPDATE operations SET is_open = 0 WHERE id = ?", operationId)
            exec(
                "DELETE FROM operations WHERE id = ? AND NOT EXISTS" +
                    " (SELECT 1 FROM change_log WHERE operation_id = operations.id)",
                operationId,
            )
            exec("COMMIT")
            result
        } catch (error: Throwable) {
            try { exec("ROLLBACK") } catch (_: Exception) {}
            throw error
        }
    }

    /** Transakcja bez wpisu w dzienniku, np. dla migracji. */
    fun <T> transaction(block: () -> T): T = synchronized(lock) {
        exec("BEGIN IMMEDIATE")
        try {
            val result = block()
            exec("COMMIT")
            result
        } catch (error: Throwable) {
            try { exec("ROLLBACK") } catch (_: Exception) {}
            throw error
        }
    }

    fun close() = synchronized(lock) { connection.close() }

    private fun <T> withStatement(sql: String, args: Array<out Any?>, block: (SQLiteStatement) -> T): T {
        val statement = connection.prepare(sql)
        try {
            args.forEachIndexed { index, value ->
                val position = index + 1
                when (value) {
                    null -> statement.bindNull(position)
                    is Long -> statement.bindLong(position, value)
                    is Int -> statement.bindLong(position, value.toLong())
                    is Boolean -> statement.bindLong(position, if (value) 1L else 0L)
                    is Double -> statement.bindDouble(position, value)
                    is String -> statement.bindText(position, value)
                    else -> statement.bindText(position, value.toString())
                }
            }
            return block(statement)
        } finally {
            statement.close()
        }
    }

    companion object {
        private val driver = BundledSQLiteDriver()

        fun open(path: String): Db = Db(path, driver.open(path))
    }
}

fun SQLiteStatement.longOrNull(index: Int): Long? = if (isNull(index)) null else getLong(index)
fun SQLiteStatement.textOrNull(index: Int): String? = if (isNull(index)) null else getText(index)
fun SQLiteStatement.intOrNull(index: Int): Int? = if (isNull(index)) null else getLong(index).toInt()

fun isUniqueViolation(error: Throwable): Boolean =
    error.message?.contains("UNIQUE", ignoreCase = true) == true
