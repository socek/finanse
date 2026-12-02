package io.github.socek.finanse.data

import android.content.Context
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Plik bazy na telefonie: otwarcie z migracjami, kopie przy uruchomieniu oraz wymiana
 * pliku z aplikacją na komputer (eksport i import całej bazy).
 */
class Storage(context: Context) {
    private val appContext = context.applicationContext
    val databaseFile: File = appContext.getDatabasePath(DATABASE_NAME)
    val backupsDir: File = File(appContext.filesDir, "backups")
    private val migrations: List<Migration> = loadMigrations()
    val latestVersion: Int = Migrations.latest(migrations)

    @Volatile
    private var current: Db? = null

    val db: Db get() = current ?: synchronized(this) { current ?: openDatabase().also { current = it } }

    val repository = Repository { db }
    val loans = Loans({ db }, repository)
    val sync = Sync({ db }, appContext.assets.open("sync_spec.json").bufferedReader().use { it.readText() })
    val driveSync = DriveSync(this)
    val cacheDir: File get() = appContext.cacheDir
    val prefs: android.content.SharedPreferences = appContext.getSharedPreferences("finanse", Context.MODE_PRIVATE)

    private fun loadMigrations(): List<Migration> {
        val assets = appContext.assets
        return assets.list("migrations").orEmpty()
            .filter { it.endsWith(".sql") }
            .map { name ->
                Migration(name.take(3).toInt(), assets.open("migrations/$name").bufferedReader().use { it.readText() })
            }
            .sortedBy { it.number }
    }

    private fun openDatabase(): Db {
        databaseFile.parentFile?.mkdirs()
        backupOnStartup()
        val db = Db.open(databaseFile.absolutePath)
        try {
            Migrations.migrate(db, migrations)
        } catch (error: Throwable) {
            db.close()
            throw error
        }
        return db
    }

    /** Kopia całej bazy przy każdym uruchomieniu; zostawia [BACKUPS_KEPT] najnowszych. */
    private fun backupOnStartup() {
        if (!databaseFile.exists()) return
        backupsDir.mkdirs()
        val target = File(backupsDir, "finanse-${timestamp()}.db")
        val temporary = File(backupsDir, "${target.name}.tmp")
        databaseFile.copyTo(temporary, overwrite = true)
        temporary.renameTo(target)
        startupBackups().drop(BACKUPS_KEPT).forEach { it.delete() }
    }

    private fun startupBackups(): List<File> =
        backupsDir.listFiles { file -> STARTUP_BACKUP.matches(file.name) }.orEmpty().sortedByDescending { it.name }

    /** Wszystkie kopie, od najnowszych: przy uruchomieniu i sprzed przywrócenia. */
    fun backups(): List<File> =
        backupsDir.listFiles { file -> file.name.endsWith(".db") }.orEmpty().sortedByDescending { it.lastModified() }

    fun info(): DatabaseInfo = DatabaseInfo(
        path = databaseFile.absolutePath,
        sizeBytes = databaseFile.length(),
        schemaVersion = Migrations.userVersion(db),
        wallets = db.long("SELECT COUNT(*) FROM wallets"),
        transactions = db.long("SELECT COUNT(*) FROM transactions"),
    )

    /** Spójna kopia całej bazy, którą aplikacja na komputer otworzy albo przywróci. */
    fun export(output: OutputStream) {
        val temporary = File(appContext.cacheDir, "export-${timestamp()}.db")
        try {
            db.exec("VACUUM INTO ?", temporary.absolutePath)
            temporary.inputStream().use { it.copyTo(output) }
        } finally {
            temporary.delete()
        }
    }

    fun exportFileName(): String = "finanse-${timestamp()}.db"

    /**
     * Zastępuje bazę kopią, np. z komputera, i migruje ją do bieżącej wersji. Obecną bazę
     * najpierw zapisuje wśród kopii, żeby dało się wrócić. Zwraca nazwę tej kopii.
     */
    fun restore(input: InputStream): String {
        val candidate = File(appContext.cacheDir, "import-${timestamp()}.db")
        try {
            input.use { source -> candidate.outputStream().use { source.copyTo(it) } }
            checkBackup(candidate)

            backupsDir.mkdirs()
            val safety = File(backupsDir, "finanse-$RESTORE_INFIX-${timestamp()}.db")
            db.exec("VACUUM INTO ?", safety.absolutePath)

            synchronized(this) {
                current?.close()
                current = null
                replaceDatabaseWith(candidate)
                try {
                    current = Db.open(databaseFile.absolutePath).also { opened ->
                        try { Migrations.migrate(opened, migrations) } catch (error: Throwable) { opened.close(); throw error }
                    }
                } catch (error: Throwable) {
                    replaceDatabaseWith(safety)
                    current = null
                    throw ValidationException(
                        "Nie udało się zaktualizować kopii do bieżącej wersji: ${error.message}\nDane zostały bez zmian.",
                    )
                }
            }
            return safety.name
        } finally {
            candidate.delete()
        }
    }

    fun restore(backup: File): String = restore(backup.inputStream())

    private fun replaceDatabaseWith(source: File) {
        File("${databaseFile.absolutePath}-journal").delete()
        File("${databaseFile.absolutePath}-wal").delete()
        File("${databaseFile.absolutePath}-shm").delete()
        source.copyTo(databaseFile, overwrite = true)
    }

    /** Sprawdza, czy plik jest kopią bazy Finanse, jak check_backup w finanse/db.py. */
    private fun checkBackup(file: File) {
        val header = file.inputStream().use { stream -> ByteArray(16).also { stream.read(it) } }
        if (!header.contentEquals("SQLite format 3\u0000".toByteArray(Charsets.US_ASCII))) {
            throw ValidationException("Wybrany plik nie jest bazą danych SQLite.")
        }
        val copy = try {
            Db.open(file.absolutePath)
        } catch (error: Exception) {
            throw ValidationException("Nie da się odczytać kopii: ${error.message}")
        }
        try {
            if (copy.one("PRAGMA quick_check") { it.getText(0) } != "ok") {
                throw ValidationException("Kopia jest uszkodzona.")
            }
            val version = Migrations.userVersion(copy)
            val hasWallets = copy.one("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'wallets'") { true } != null
            if (version == 0 || !hasWallets) throw ValidationException("Wybrany plik nie jest kopią bazy Finanse.")
            if (version > latestVersion) {
                throw ValidationException(
                    "Kopia pochodzi z nowszej wersji aplikacji (schemat $version, ta wersja zna $latestVersion).",
                )
            }
        } catch (error: ValidationException) {
            throw error
        } catch (error: Exception) {
            throw ValidationException("Nie da się odczytać kopii: ${error.message}")
        } finally {
            copy.close()
        }
    }

    companion object {
        const val DATABASE_NAME = "finanse.db"
        const val BACKUPS_KEPT = 10
        const val RESTORE_INFIX = "przed-przywroceniem"
        private val STARTUP_BACKUP = Regex("finanse-[0-9]{8}-[0-9]{6}\\.db")
        private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

        private fun timestamp(): String = LocalDateTime.now().format(STAMP)

        @Volatile
        private var instance: Storage? = null

        fun get(context: Context): Storage =
            instance ?: synchronized(this) { instance ?: Storage(context).also { instance = it } }
    }
}
