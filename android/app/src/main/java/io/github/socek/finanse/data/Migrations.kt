package io.github.socek.finanse.data

import java.io.File

/** Migracja schematu: numer z nazwy pliku NNN_nazwa.sql i jej treść. */
data class Migration(val number: Int, val sql: String)

/** Te same kroki co init_db w finanse/db.py, z tymi samymi plikami migracji. */
object Migrations {
    fun latest(migrations: List<Migration>): Int = migrations.maxOf { it.number }

    fun userVersion(db: Db): Int = db.long("PRAGMA user_version").toInt()

    fun migrate(db: Db, migrations: List<Migration>) {
        // Migracje przebudowują tabele, a DROP TABLE przy włączonych kluczach obcych
        // skasowałby kaskadowo wiersze zależne. Spójność sprawdzamy przed COMMIT.
        db.exec("PRAGMA foreign_keys = OFF")
        val version = userVersion(db)
        val pending = migrations.filter { it.number > version }.sortedBy { it.number }
        val hasTables = db.one("SELECT 1 FROM sqlite_master WHERE type = 'table' LIMIT 1") { true } != null
        if (pending.isNotEmpty() && hasTables) {
            // Kopia przed migracją; istniejącej starszej kopii nie nadpisuje.
            val backup = File("${db.path}.backup-v$version")
            if (!backup.exists()) db.exec("VACUUM INTO ?", backup.absolutePath)
        }
        for (migration in pending) {
            db.transaction {
                for (statement in SqlSplitter.split(migration.sql)) db.exec(statement)
                db.exec("PRAGMA user_version = ${migration.number}")
                if (db.one("PRAGMA foreign_key_check") { true } != null) {
                    throw IllegalStateException("Migracja ${migration.number} naruszyła klucze obce.")
                }
            }
        }
        db.exec("PRAGMA foreign_keys = ON")
    }
}
