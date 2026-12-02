package io.github.socek.finanse.data

import androidx.sqlite.SQLiteStatement
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

/** Pliki synchronizacji: lista, pobranie, wysłanie i usunięcie, np. folder na Dysku. */
interface SyncTransport {
    fun list(): List<String>
    fun download(name: String): ByteArray
    fun upload(name: String, data: ByteArray)
    fun delete(name: String)
}

class SyncException(message: String) : Exception(message)

private class MissingReference : Exception()

/** Wynik synchronizacji: liczba wysłanych i wczytanych plików oraz pominięte zmiany. */
data class SyncResult(val sent: Int, val received: Int, val warnings: List<String>)

private data class ChildSpec(val parent: String, val refs: Map<String, String>, val order: String)

private data class TableSpec(
    val refs: Map<String, String>,
    val unique: List<List<String>>,
    val rename: String?,
    val children: Map<String, ChildSpec>,
)

/**
 * Synchronizacja przez pliki zmian, ta sama co w finanse/sync.py: format plików, reguły
 * konfliktów i kolejność muszą być w obu miejscach takie same.
 *
 * Każde urządzenie zapisuje własne zmiany do plików `changes-…json`, a pliki innych urządzeń
 * wczytuje u siebie. Klucze obce są w plikach jako uid wierszy. Transakcja z produktami
 * i tagami to jedna całość. Przy zmianie tego samego wiersza na dwóch urządzeniach wygrywa
 * późniejsza (wersja to czas i urządzenie). Drugie urządzenie zaczyna od kopii bazy
 * pierwszego (`snapshot-…db`).
 */
class Sync(private val dbProvider: () -> Db, specJson: String) {
    private val db: Db get() = dbProvider()
    private val spec: Map<String, TableSpec> = parseSpec(specJson)

    // ------------------------------------------------------------ stan w bazie

    fun meta(key: String): String? = db.one("SELECT value FROM sync_meta WHERE key = ?", key) { it.getText(0) }

    private fun setMeta(key: String, value: Any?) {
        if (value == null) {
            db.exec("DELETE FROM sync_meta WHERE key = ?", key)
        } else {
            db.exec(
                "INSERT INTO sync_meta (key, value) VALUES (?, ?) ON CONFLICT (key) DO UPDATE SET value = excluded.value",
                key, value.toString(),
            )
        }
    }

    fun deviceId(): String = meta("device_id") ?: newId().also { id -> db.transaction { setMeta("device_id", id) } }

    /** Nazwa kopii bazy, od której zaczęła się synchronizacja tej bazy, albo null. */
    fun group(): String? = meta("group")

    fun lastSync(): String? = meta("last_sync")

    // ------------------------------------------------------------ wiersze w postaci do pliku

    private fun columns(table: String): List<Pair<String, Boolean>> =
        db.query("PRAGMA table_info($table)") { it.getText(1) to (it.getLong(3) != 0L) }
            .filter { it.first != "id" && it.first != "uid" }

    private fun value(statement: SQLiteStatement, index: Int): Any? = when (statement.getText(index)) {
        "integer" -> statement.getLong(index + 1)
        "real" -> statement.getDouble(index + 1)
        "text" -> statement.getText(index + 1)
        else -> null
    }

    /** Wiersze jako mapy kolumna → wartość, z typami jak w SQLite. */
    private fun rows(table: String, columns: List<String>, where: String, vararg args: Any?): List<Map<String, Any?>> {
        if (columns.isEmpty()) return db.query("SELECT 1 FROM $table $where", *args) { emptyMap<String, Any?>() }
        val select = columns.joinToString(", ") { "typeof(\"$it\"), \"$it\"" }
        return db.query("SELECT $select FROM $table $where", *args) { statement ->
            columns.mapIndexed { index, column -> column to value(statement, index * 2) }.toMap()
        }
    }

    private fun uidOf(table: String, rowId: Long?): String? =
        rowId?.let { db.one("SELECT uid FROM $table WHERE id = ?", it) { s -> s.textOrNull(0) } }

    private fun idOf(table: String, uid: String?): Long? =
        uid?.let { db.one("SELECT id FROM $table WHERE uid = ?", it) { s -> s.getLong(0) } }

    private fun toJson(values: Map<String, Any?>, refs: Map<String, String>): JSONObject {
        val json = JSONObject()
        for ((column, value) in values) {
            val out = if (column in refs) uidOf(refs.getValue(column), value as Long?) else value
            json.put(column, out ?: JSONObject.NULL)
        }
        return json
    }

    /** Wiersz z uid zamiast kluczy obcych, razem z wierszami podrzędnymi; null, gdy go nie ma. */
    private fun rowPayload(table: String, rowId: Long): JSONObject? {
        val tableSpec = spec.getValue(table)
        val values = rows(table, columns(table).map { it.first }, "WHERE id = ?", rowId).firstOrNull() ?: return null
        val payload = toJson(values, tableSpec.refs)
        for ((child, childSpec) in tableSpec.children) {
            val childColumns = columns(child).map { it.first }.filter { it != childSpec.parent }
            val list = JSONArray()
            rows(child, childColumns, "WHERE ${childSpec.parent} = ? ORDER BY ${childSpec.order}", rowId)
                .forEach { list.put(toJson(it, childSpec.refs)) }
            payload.put(child, list)
        }
        return payload
    }

    // ------------------------------------------------------------ wysyłanie własnych zmian

    private data class Change(val id: Long, val table: String, val rowId: Long, val uid: String?, val deleted: Boolean, val remote: Boolean, val changedAt: String)

    /**
     * Zapisuje nowe lokalne zmiany jako plik w sync_outbox; zwraca jego nazwę albo null.
     * Kolejność operacji to kolejność pierwszej zmiany wiersza, więc rodzic jest przed dziećmi.
     */
    fun prepareChanges(): String? {
        val device = deviceId()
        val cursor = meta("export_cursor")?.toLong() ?: 0L
        val changes = db.query(
            "SELECT id, table_name, row_id, uid, deleted, remote, changed_at FROM sync_changes WHERE id > ? ORDER BY id",
            cursor,
        ) { Change(it.getLong(0), it.getText(1), it.getLong(2), it.textOrNull(3), it.getLong(4) != 0L, it.getLong(5) != 0L, it.getText(6)) }
        if (changes.isEmpty()) return null
        val lastId = changes.last().id

        val upserts = LinkedHashMap<Triple<String, Long, Int>, Array<Any>>() // pozycja, czas
        val deletes = LinkedHashMap<Pair<String, String>, Array<Any>>()
        val generation = mutableMapOf<Pair<String, Long>, Int>()
        changes.forEachIndexed { position, change ->
            if (change.remote || change.table !in spec) return@forEachIndexed
            val rowKey = change.table to change.rowId
            if (change.deleted) {
                change.uid?.let { deletes[change.table to it] = arrayOf<Any>(position, change.changedAt) }
                generation[rowKey] = (generation[rowKey] ?: 0) + 1
                return@forEachIndexed
            }
            val key = Triple(change.table, change.rowId, generation[rowKey] ?: 0)
            val existing = upserts[key]
            if (existing != null) existing[1] = change.changedAt else upserts[key] = arrayOf<Any>(position, change.changedAt)
        }

        val ops = mutableListOf<Pair<Int, JSONObject>>()
        for ((key, data) in upserts) {
            val (table, rowId, gen) = key
            if (gen != (generation[table to rowId] ?: 0)) continue
            val uid = uidOf(table, rowId) ?: continue
            val payload = rowPayload(table, rowId) ?: continue
            ops.add(
                data[0] as Int to JSONObject().put("t", table).put("uid", uid).put("v", "${data[1]}|$device").put("row", payload),
            )
        }
        for ((key, data) in deletes) {
            val (table, uid) = key
            if (idOf(table, uid) != null) continue
            ops.add(data[0] as Int to JSONObject().put("t", table).put("uid", uid).put("v", "${data[1]}|$device").put("d", 1))
        }
        val sorted = ops.sortedBy { it.first }.map { it.second }

        return db.transaction {
            var name: String? = null
            if (sorted.isNotEmpty()) {
                val now = now()
                val seq = (meta("seq")?.toLong() ?: 0L) + 1
                name = "changes-${stamp(now)}-$device-${seq.toString().padStart(6, '0')}.json"
                val document = JSONObject()
                    .put("format", FORMAT)
                    .put("device", device)
                    .put("seq", seq)
                    .put("schema", db.long("PRAGMA user_version"))
                    .put("created_at", now)
                    .put("ops", JSONArray(sorted))
                for (op in sorted) setVersion(op.getString("t"), op.getString("uid"), op.getString("v"))
                db.exec("INSERT INTO sync_outbox (name, payload) VALUES (?, ?)", name, document.toString())
                db.exec("INSERT OR IGNORE INTO sync_applied (name) VALUES (?)", name)
                setMeta("seq", seq)
            }
            setMeta("export_cursor", lastId)
            db.exec("DELETE FROM sync_changes WHERE id <= ?", lastId)
            name
        }
    }

    private fun outbox(): List<Pair<String, String>> =
        db.query("SELECT name, payload FROM sync_outbox ORDER BY name") { it.getText(0) to it.getText(1) }

    // ------------------------------------------------------------ wczytywanie cudzych zmian

    private fun version(table: String, uid: String): String =
        db.one("SELECT version FROM sync_versions WHERE table_name = ? AND uid = ?", table, uid) { it.getText(0) } ?: ""

    private fun setVersion(table: String, uid: String, version: String) {
        db.exec(
            "INSERT INTO sync_versions (table_name, uid, version) VALUES (?, ?, ?)" +
                " ON CONFLICT (table_name, uid) DO UPDATE SET version = excluded.version",
            table, uid, version,
        )
    }

    /** Wersja wiersza w tej bazie, z lokalnymi zmianami jeszcze niezapisanymi do pliku. */
    private fun localVersion(table: String, uid: String): String {
        var result = version(table, uid)
        val rowId = idOf(table, uid)
        val pending = db.one(
            "SELECT MAX(changed_at) FROM sync_changes WHERE remote = 0 AND table_name = ? AND (row_id = ? OR uid = ?)",
            table, rowId, uid,
        ) { it.textOrNull(0) }
        if (pending != null) {
            val candidate = "$pending|${meta("device_id").orEmpty()}"
            if (candidate > result) result = candidate
        }
        return result
    }

    private fun jsonValue(json: JSONObject, key: String): Any? = json.opt(key).takeUnless { it == JSONObject.NULL }

    /** Wartości z uid zamienionymi na lokalne id; null, gdy brak wymaganego wiersza bez `strict`. */
    private fun localValues(
        json: JSONObject, keys: List<String>, refs: Map<String, String>, notNull: Set<String>, strict: Boolean,
    ): MutableMap<String, Any?>? {
        val local = LinkedHashMap<String, Any?>()
        for (key in keys) {
            var value = jsonValue(json, key)
            if (key in refs && value != null) {
                val rowId = idOf(refs.getValue(key), value.toString())
                if (rowId == null && key in notNull) {
                    if (strict) throw MissingReference()
                    return null
                }
                value = rowId
            }
            local[key] = value
        }
        return local
    }

    private fun freeName(table: String, column: String, name: String): String {
        var number = 2
        while (db.one("SELECT 1 FROM $table WHERE $column = ?", "$name ($number)") { true } != null) number++
        return "$name ($number)"
    }

    /**
     * Usuwa przeszkodę w unikalnej kolumnie; false, gdy przychodzący wiersz ma ustąpić.
     * Przy nazwach numer dostaje wiersz o większym uid, w pozostałych zostaje nowsza wersja.
     */
    private fun resolveUnique(table: String, uid: String, version: String, values: MutableMap<String, Any?>): Boolean {
        val tableSpec = spec.getValue(table)
        for (group in tableSpec.unique) {
            if (group.any { values[it] == null }) continue
            val where = group.joinToString(" AND ") { "$it = ?" }
            val other = db.one(
                "SELECT id, uid FROM $table WHERE $where AND uid IS NOT ?",
                *(group.map { values[it] } + uid).toTypedArray(),
            ) { it.getLong(0) to it.textOrNull(1).orEmpty() } ?: continue
            val rename = tableSpec.rename
            if (rename != null && group == listOf(rename)) {
                if (uid > other.second) {
                    values[rename] = freeName(table, rename, values[rename].toString())
                } else {
                    db.exec("UPDATE $table SET $rename = ? WHERE id = ?", freeName(table, rename, values[rename].toString()), other.first)
                }
            } else if (version > localVersion(table, other.second)) {
                db.exec("DELETE FROM $table WHERE id = ?", other.first)
            } else {
                return false
            }
        }
        return true
    }

    private fun applyOp(op: JSONObject, final: Boolean) {
        val table = op.getString("t")
        val uid = op.getString("uid")
        val version = op.getString("v")
        val tableSpec = spec[table] ?: return
        if (version <= localVersion(table, uid)) return
        var rowId = idOf(table, uid)
        if (op.optInt("d", 0) == 1) {
            if (rowId != null) db.exec("DELETE FROM $table WHERE id = ?", rowId)
            setVersion(table, uid, version)
            return
        }
        val payload = op.getJSONObject("row")
        val info = columns(table)
        val names = info.map { it.first }.filter { payload.has(it) }
        val notNull = info.filter { it.second }.map { it.first }.toSet()
        val values = localValues(payload, names, tableSpec.refs, notNull, strict = true)!!
        if (!resolveUnique(table, uid, version, values)) {
            setVersion(table, uid, version)
            if (rowId != null) db.exec("DELETE FROM $table WHERE id = ?", rowId)
            return
        }
        val keys = values.keys.toList()
        if (rowId == null) {
            val marks = (keys.map { "?" } + "?").joinToString(", ")
            rowId = db.insert(
                "INSERT INTO $table (${(keys + "uid").joinToString(", ") { "\"$it\"" }}) VALUES ($marks)",
                *(keys.map { values[it] } + uid).toTypedArray(),
            )
        } else if (keys.isNotEmpty()) {
            db.exec(
                "UPDATE $table SET ${keys.joinToString(", ") { "\"$it\" = ?" }} WHERE id = ?",
                *(keys.map { values[it] } + rowId).toTypedArray(),
            )
        }
        for ((child, childSpec) in tableSpec.children) {
            val list = payload.optJSONArray(child) ?: continue
            val childInfo = columns(child)
            val childNotNull = childInfo.filter { it.second }.map { it.first }.toSet()
            db.exec("DELETE FROM $child WHERE ${childSpec.parent} = ?", rowId)
            for (index in 0 until list.length()) {
                val item = list.getJSONObject(index)
                val childKeys = childInfo.map { it.first }.filter { it != childSpec.parent && item.has(it) }
                val local = localValues(item, childKeys, childSpec.refs, childNotNull, strict = !final) ?: continue
                local[childSpec.parent] = rowId
                val columnsSql = local.keys.joinToString(", ") { "\"$it\"" }
                db.exec(
                    "INSERT OR IGNORE INTO $child ($columnsSql) VALUES (${local.keys.joinToString(", ") { "?" }})",
                    *local.values.toTypedArray(),
                )
            }
        }
        setVersion(table, uid, version)
    }

    /** Wczytuje plik zmian innego urządzenia; zwraca ostrzeżenia dla użytkownika. */
    fun applyChanges(document: JSONObject, name: String): List<String> {
        if (document.optInt("format") != FORMAT) throw SyncException("Plik $name ma nieznany format. Zaktualizuj aplikację.")
        if (document.optLong("schema") > db.long("PRAGMA user_version")) {
            throw SyncException("Plik $name pochodzi z nowszej wersji aplikacji. Zaktualizuj aplikację na tym telefonie.")
        }
        val warnings = mutableListOf<String>()
        val ops = document.optJSONArray("ops") ?: JSONArray()

        fun applyAll(list: List<JSONObject>, final: Boolean): List<JSONObject> {
            val deferred = mutableListOf<JSONObject>()
            for (op in list) {
                db.exec("SAVEPOINT sync_op")
                try {
                    applyOp(op, final)
                } catch (_: MissingReference) {
                    db.exec("ROLLBACK TO sync_op")
                    deferred.add(op)
                } catch (error: Exception) {
                    db.exec("ROLLBACK TO sync_op")
                    warnings.add("Pominięto zmianę w ${op.optString("t")}: ${error.message}")
                }
                db.exec("RELEASE sync_op")
            }
            return deferred
        }

        db.operation {
            db.exec("UPDATE operations SET remote = 1 WHERE is_open = 1")
            var pending = (0 until ops.length()).map { ops.getJSONObject(it) }
            for (attempt in 0 until MAX_PASSES) {
                if (pending.isEmpty()) break
                val deferred = applyAll(pending, final = false)
                val progress = deferred.size < pending.size
                pending = deferred
                if (!progress) break
            }
            for (op in applyAll(pending, final = true)) {
                warnings.add("Pominięto zmianę w ${op.optString("t")}: brakuje powiązanego wiersza, np. usuniętego portfela.")
            }
            db.exec("INSERT OR IGNORE INTO sync_applied (name) VALUES (?)", name)
        }
        return warnings
    }

    private fun isApplied(name: String): Boolean = db.one("SELECT 1 FROM sync_applied WHERE name = ?", name) { true } != null

    /** Pliki zmian innych urządzeń do wczytania, w kolejności powstania. */
    private fun pendingRemote(names: List<String>): List<String> {
        val own = deviceId()
        return names.mapNotNull { name ->
            val match = CHANGES_NAME.matchEntire(name) ?: return@mapNotNull null
            if (match.groupValues[2] == own || isApplied(name)) null
            else Triple(match.groupValues[1], match.groupValues[2], match.groupValues[3]) to name
        }.sortedWith(compareBy({ it.first.first }, { it.first.second }, { it.first.third })).map { it.second }
    }

    // ------------------------------------------------------------ cała synchronizacja

    /** Wysyła własne zmiany i wczytuje cudze. */
    fun synchronize(transport: SyncTransport): SyncResult {
        val names = transport.list()
        val current = group() ?: throw SyncException("Synchronizacja nie jest włączona.")
        if (current !in names) {
            throw SyncException(
                if (latestSnapshot(names) != null) {
                    "Synchronizację na Dysku zaczęto od nowa na innym urządzeniu. Dołącz ponownie, żeby pobrać jej dane."
                } else {
                    "Na Dysku nie ma już danych synchronizacji. Włącz ją ponownie."
                },
            )
        }
        prepareChanges()
        var sent = 0
        for ((name, payload) in outbox()) {
            transport.upload(name, payload.toByteArray(Charsets.UTF_8))
            db.exec("DELETE FROM sync_outbox WHERE name = ?", name)
            sent++
        }
        val warnings = mutableListOf<String>()
        var received = 0
        for (name in pendingRemote(names)) {
            val document = try {
                JSONObject(transport.download(name).toString(Charsets.UTF_8))
            } catch (error: org.json.JSONException) {
                throw SyncException("Plik $name jest uszkodzony: ${error.message}")
            }
            warnings += applyChanges(document, name)
            received++
        }
        db.transaction { setMeta("last_sync", LOCAL_TIME.format(java.time.LocalDateTime.now())) }
        return SyncResult(sent, received, warnings)
    }

    /** Pierwsze urządzenie: usuwa pliki poprzedniej synchronizacji i wysyła kopię bazy. */
    fun start(transport: SyncTransport, workdir: File): String {
        for (old in transport.list()) {
            if (CHANGES_NAME.matches(old) || SNAPSHOT_NAME.matches(old)) transport.delete(old)
        }
        val name = "snapshot-${stamp(now())}-${deviceId()}.db"
        val target = File(workdir, name)
        try {
            prepareChanges()
            db.transaction {
                setMeta("group", name)
                db.exec("DELETE FROM sync_outbox")
            }
            target.delete()
            db.exec("VACUUM INTO ?", target.absolutePath)
            val copy = Db.open(target.absolutePath)
            try {
                copy.exec("DELETE FROM sync_outbox")
            } finally {
                copy.close()
            }
            transport.upload(name, target.readBytes())
        } finally {
            target.delete()
        }
        return name
    }

    /** Po zastąpieniu bazy kopią innego urządzenia: nowe urządzenie z czystym stanem wysyłki. */
    fun joined() {
        db.transaction {
            setMeta("device_id", newId())
            setMeta("seq", 0)
            setMeta("export_cursor", db.long("SELECT COALESCE(MAX(id), 0) FROM sync_changes"))
            db.exec("DELETE FROM sync_changes")
            db.exec("DELETE FROM sync_outbox")
        }
    }

    /** Kończy synchronizację tej bazy; dane zostają. */
    fun leave() {
        db.transaction {
            setMeta("group", null)
            db.exec("DELETE FROM sync_outbox")
        }
    }

    companion object {
        const val FORMAT = 1
        private const val MAX_PASSES = 5
        val CHANGES_NAME = Regex("changes-([0-9]{8}T[0-9]{9})-([0-9a-f]{32})-([0-9]{6})\\.json")
        val SNAPSHOT_NAME = Regex("snapshot-([0-9]{8}T[0-9]{9})-([0-9a-f]{32})\\.db")
        private val VERSION_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
        private val LOCAL_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

        fun now(): String = VERSION_TIME.format(Instant.now())

        /** Znacznik do nazw plików, np. 20261202T182118429. */
        fun stamp(now: String): String = now.filter { it.isDigit() || it == 'T' }.take(18)

        fun newId(): String = UUID.randomUUID().toString().replace("-", "")

        fun latestSnapshot(names: List<String>): String? = names.filter { SNAPSHOT_NAME.matches(it) }.maxOrNull()

        private fun parseSpec(text: String): Map<String, TableSpec> {
            val tables = JSONObject(text).getJSONObject("tables")
            fun refs(json: JSONObject?): Map<String, String> =
                if (json == null) emptyMap() else json.keys().asSequence().associateWith { json.getString(it) }
            return tables.keys().asSequence().associateWith { name ->
                val table = tables.getJSONObject(name)
                val unique = table.optJSONArray("unique")?.let { groups ->
                    (0 until groups.length()).map { i ->
                        val group = groups.getJSONArray(i)
                        (0 until group.length()).map { group.getString(it) }
                    }
                }.orEmpty()
                val children = table.optJSONObject("children")?.let { all ->
                    all.keys().asSequence().associateWith { child ->
                        val c = all.getJSONObject(child)
                        ChildSpec(c.getString("parent"), refs(c.optJSONObject("refs")), c.getString("order"))
                    }
                }.orEmpty()
                TableSpec(refs(table.optJSONObject("refs")), unique, table.optString("rename").ifEmpty { null }, children)
            }
        }
    }
}
