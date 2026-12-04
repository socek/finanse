package io.github.socek.finanse.notifications

import android.content.Context
import io.github.socek.finanse.data.Db
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Aplikacja, której powiadomienia o płatnościach zbieramy. */
data class PaymentSource(val packageName: String, val name: String)

val PAYMENT_SOURCES = listOf(
    PaymentSource("pl.ing.mojeing", "ING"),
    PaymentSource("pl.pkobp.iko", "IKO"),
    PaymentSource("com.revolut.revolut", "Revolut"),
)

fun sourceName(packageName: String): String =
    PAYMENT_SOURCES.firstOrNull { it.packageName == packageName }?.name ?: packageName

/** Płatność z powiadomienia, czekająca na dodanie jako transakcja albo odrzucenie. */
data class InboxItem(
    val id: Long,
    val source: String,
    val postedAt: Long,
    val title: String,
    val text: String,
    val cents: Long,
    val currency: String,
    val kind: String,
    val merchant: String?,
)

/**
 * Skrzynka płatności z powiadomień, w osobnym pliku `inbox.db`: nie jest częścią danych
 * finansowych i nie synchronizuje się z komputerem. Niczego nie dodaje do portfeli sama;
 * transakcję tworzy użytkownik z formularza.
 */
class Inbox private constructor(context: Context) {
    private val db = Db.open(context.getDatabasePath(FILE).also { it.parentFile?.mkdirs() }.absolutePath)
    private val prefs = context.getSharedPreferences("finanse", Context.MODE_PRIVATE)

    private val _pending = MutableStateFlow(0)

    /** Liczba płatności do przejrzenia; zmienia się, gdy przyjdzie powiadomienie. */
    val pending: StateFlow<Int> get() = _pending

    init {
        db.exec(
            """
            CREATE TABLE IF NOT EXISTS payments (
                id             INTEGER PRIMARY KEY,
                source         TEXT NOT NULL,
                posted_at      INTEGER NOT NULL,
                title          TEXT NOT NULL,
                text           TEXT NOT NULL,
                cents          INTEGER NOT NULL,
                currency       TEXT NOT NULL,
                kind           TEXT NOT NULL,
                merchant       TEXT,
                status         TEXT NOT NULL DEFAULT 'pending',
                transaction_id INTEGER,
                fingerprint    TEXT NOT NULL UNIQUE
            )
            """,
        )
        // Załatwione pozycje są potrzebne tylko do rozpoznawania powtórzonych powiadomień.
        db.exec("DELETE FROM payments WHERE status != 'pending' AND posted_at < ?", System.currentTimeMillis() - KEEP_MS)
        refresh()
    }

    private fun refresh() {
        _pending.value = db.long("SELECT COUNT(*) FROM payments WHERE status = 'pending'").toInt()
    }

    /** Aplikacje, z których zbieramy powiadomienia; domyślnie wszystkie znane. */
    fun enabledSources(): Set<String> =
        prefs.getStringSet(SOURCES_KEY, null) ?: PAYMENT_SOURCES.map { it.packageName }.toSet()

    fun setSourceEnabled(packageName: String, enabled: Boolean) {
        val sources = enabledSources().toMutableSet()
        if (enabled) sources.add(packageName) else sources.remove(packageName)
        prefs.edit().putStringSet(SOURCES_KEY, sources).apply()
    }

    /**
     * Zapisuje płatność z powiadomienia. To samo powiadomienie przychodzi czasem kilka razy
     * (np. po aktualizacji), więc identyczna treść z tej samej aplikacji w ciągu 10 minut
     * trafia do skrzynki raz. Zwraca false dla powtórzenia.
     */
    fun add(source: String, postedAt: Long, title: String, text: String, payment: ParsedPayment): Boolean {
        val fingerprint = "$source|$title|$text|${postedAt / DEDUPLICATION_MS}"
        val before = db.long("SELECT COUNT(*) FROM payments")
        db.exec(
            """
            INSERT OR IGNORE INTO payments
                (source, posted_at, title, text, cents, currency, kind, merchant, fingerprint)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            source, postedAt, title, text, payment.cents, payment.currency, payment.kind, payment.merchant, fingerprint,
        )
        val added = db.long("SELECT COUNT(*) FROM payments") > before
        refresh()
        return added
    }

    fun pendingItems(): List<InboxItem> = db.query(
        """
        SELECT id, source, posted_at, title, text, cents, currency, kind, merchant
        FROM payments WHERE status = 'pending' ORDER BY posted_at DESC, id DESC
        """,
    ) {
        InboxItem(
            it.getLong(0), it.getText(1), it.getLong(2), it.getText(3), it.getText(4),
            it.getLong(5), it.getText(6), it.getText(7), if (it.isNull(8)) null else it.getText(8),
        )
    }

    fun item(id: Long): InboxItem? = pendingItems().firstOrNull { it.id == id }

    fun markAdded(id: Long, transactionId: Long) {
        db.exec("UPDATE payments SET status = 'added', transaction_id = ? WHERE id = ?", transactionId, id)
        refresh()
    }

    fun dismiss(id: Long) {
        db.exec("UPDATE payments SET status = 'dismissed' WHERE id = ?", id)
        refresh()
    }

    fun dismissAll() {
        db.exec("UPDATE payments SET status = 'dismissed' WHERE status = 'pending'")
        refresh()
    }

    /** Portfel ostatnio wybrany dla płatności z tej aplikacji i waluty. */
    fun walletFor(source: String, currency: String): Long? =
        prefs.getLong("inbox_wallet:$source:$currency", -1L).takeIf { it >= 0 }

    fun rememberWallet(source: String, currency: String, walletId: Long) {
        prefs.edit().putLong("inbox_wallet:$source:$currency", walletId).apply()
    }

    companion object {
        const val FILE = "inbox.db"
        private const val SOURCES_KEY = "inbox_sources"
        private const val DEDUPLICATION_MS = 10 * 60 * 1000L
        private const val KEEP_MS = 30L * 24 * 60 * 60 * 1000

        @Volatile
        private var instance: Inbox? = null

        fun get(context: Context): Inbox =
            instance ?: synchronized(this) { instance ?: Inbox(context.applicationContext).also { instance = it } }
    }
}
